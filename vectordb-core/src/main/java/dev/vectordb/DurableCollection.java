package dev.vectordb;

import dev.vectordb.index.HnswBuilder;
import dev.vectordb.index.HnswGraph;
import dev.vectordb.index.HnswSearcher;
import dev.vectordb.index.NodeScorer;
import dev.vectordb.index.OnHeapHnswGraph;
import dev.vectordb.index.QueryScorer;
import dev.vectordb.storage.CompactionPolicy;
import dev.vectordb.storage.DeletedRows;
import dev.vectordb.storage.FileSync;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.RecordStore;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentWriter;
import dev.vectordb.storage.WalBatch;
import dev.vectordb.storage.WalBatchCodec;
import dev.vectordb.storage.WalOperation;
import dev.vectordb.storage.WalReader;
import dev.vectordb.storage.WalWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * A collection stored in a directory, which survives a crash or a power loss (ADR-0001).
 *
 * <p>Write path: a batch is encoded and appended to the write-ahead log (WAL). A drain forces the
 * WAL (one {@code force} for all batches since the last drain), then writes those batches to the
 * records table in one transaction and to the memtable. With {@link Durability#REQUEST}, each write
 * drains before it returns. With {@link Durability#INTERVAL}, a background thread drains at a fixed
 * interval, and a write returns after the append. {@link #get} and {@link #delete} look at the
 * undrained operations first; {@link #size}, a flush, a compaction, and a close drain first. A
 * write drains when the undrained operations reach the memtable limit. When the memtable holds
 * {@link Options#memtableLimit} IDs, it flushes to an immutable segment, and the manifest
 * transaction commits the flush. Compaction runs after each flush, when {@link CompactionPolicy}
 * selects segments.
 *
 * <p>Updates across segments: the newest sequence number of an ID wins. An upsert or a delete of an
 * ID whose older version is in a segment adds a pending tombstone for that segment row. Search
 * skips pending tombstones at once, and the next flush commits them as a new deleted-rows
 * generation.
 *
 * <p>Recovery on {@link #open}: read the manifest, delete segment and deleted-rows files that it
 * does not list, open the listed segments, replay the WAL files above the flushed sequence number,
 * delete fully flushed WAL files, and rebuild the pending tombstones from the records table.
 *
 * <p>Directory layout: {@code collection.db} (settings, records table, manifest), {@code
 * seg_<id>.seg}, {@code seg_<id>.del_<gen>}, and {@code wal_<first sequence>.log}.
 *
 * <p>Concurrency (ADR-0001 decision 9). This class is thread-safe.
 *
 * <ul>
 *   <li>One writer at a time: writes, flushes, compactions, {@link #get}, and {@link #size} hold
 *       the writer lock. Only the writer uses the SQLite connection.
 *   <li>A search does not take the writer lock. It takes a short read lock to score the memtable
 *       and to acquire the current snapshot: the segment list, with the deleted rows and pending
 *       tombstones of each segment. Snapshots are immutable. A writer changes the memtable and
 *       publishes a new snapshot under the write lock, so a search always sees a memtable and
 *       pending tombstones that match.
 *   <li>Each mapped segment has a reference count. A segment that a compaction removes is unmapped,
 *       and its file deleted, only after the last search that uses it releases it.
 * </ul>
 *
 * <p>After an I/O error in a write, the collection refuses further calls. Open it again to recover
 * the acknowledged writes.
 */
public final class DurableCollection implements Closeable {

  /**
   * Tuning options.
   *
   * @param memtableLimit number of IDs in the memtable that starts a flush; also the floor size of
   *     the compaction tiers
   * @param segmentsPerTier segments of one size tier that start a compaction, and segments per
   *     merge ({@link CompactionPolicy})
   * @param storage vector storage of the segments; fixed when the collection is created
   * @param oversample with {@link Storage#INT8}: the int8 scan keeps {@code k * oversample}
   *     candidates, which are then reranked with float32. 0 turns rerank off (int8 scores only).
   * @param durability when a write is forced to disk
   * @param syncInterval with {@link Durability#INTERVAL}: the time between two background drains
   * @param hnsw the approximate index of large segments (ADR-0004)
   */
  public record Options(
      int memtableLimit,
      int segmentsPerTier,
      Storage storage,
      int oversample,
      Durability durability,
      Duration syncInterval,
      Hnsw hnsw) {
    /** Default rerank oversample factor (ADR-0005; set by the Phase 1 measurement). */
    public static final int DEFAULT_OVERSAMPLE = 4;

    /** Default sync interval of {@link Durability#INTERVAL} (ADR-0001). */
    public static final Duration DEFAULT_SYNC_INTERVAL = Duration.ofMillis(200);

    /** The shortest sync interval allowed. */
    public static final Duration MIN_SYNC_INTERVAL = Duration.ofMillis(1);

    public Options {
      if (memtableLimit < 1) {
        throw new IllegalArgumentException("memtableLimit must be at least 1");
      }
      if (segmentsPerTier < 2) {
        throw new IllegalArgumentException("segmentsPerTier must be at least 2");
      }
      Objects.requireNonNull(storage, "storage");
      if (oversample < 0) {
        throw new IllegalArgumentException("oversample must be at least 0");
      }
      Objects.requireNonNull(durability, "durability");
      if (syncInterval.compareTo(MIN_SYNC_INTERVAL) < 0) {
        throw new IllegalArgumentException("syncInterval must be at least 1 ms: " + syncInterval);
      }
      Objects.requireNonNull(hnsw, "hnsw");
    }

    /** Float32, per-request options with the given memtable limit and segments per tier. */
    public Options(int memtableLimit, int segmentsPerTier) {
      this(
          memtableLimit,
          segmentsPerTier,
          Storage.FLOAT32,
          DEFAULT_OVERSAMPLE,
          Durability.REQUEST,
          DEFAULT_SYNC_INTERVAL,
          Hnsw.DEFAULT);
    }

    /** Float32 options with the given memtable limit and 8 segments per tier. */
    public Options(int memtableLimit) {
      this(memtableLimit, 8);
    }

    /**
     * The defaults: float32, a memtable of 10,000 IDs, 8 segments per tier (Lucene's default),
     * durability per request, and HNSW graphs for segments of 20,000 rows or more.
     */
    public static Options defaults() {
      return new Options(10_000, 8);
    }

    /** These options with another storage and oversample factor. */
    public Options withStorage(Storage newStorage, int newOversample) {
      return new Options(
          memtableLimit,
          segmentsPerTier,
          newStorage,
          newOversample,
          durability,
          syncInterval,
          hnsw);
    }

    /** These options with another durability and sync interval. */
    public Options withDurability(Durability newDurability, Duration newSyncInterval) {
      return new Options(
          memtableLimit,
          segmentsPerTier,
          storage,
          oversample,
          newDurability,
          newSyncInterval,
          hnsw);
    }

    /** These options with other HNSW settings. */
    public Options withHnsw(Hnsw newHnsw) {
      return new Options(
          memtableLimit, segmentsPerTier, storage, oversample, durability, syncInterval, newHnsw);
    }
  }

  /**
   * HNSW settings (ADR-0004). A segment written with at least {@code minRows} rows gets a graph.
   * Search uses the graph of a segment with at least {@code minRows} rows when the query has no
   * filter; so {@link #OFF} also makes search exact on a collection that has graphs.
   *
   * @param m maximum neighbors per node on upper levels ({@code 2 * m} on level 0), at least 2
   * @param efConstruction build beam, at least 1
   * @param efSearch search beam on level 0, raised to {@code k} when smaller; at least 1
   * @param minRows smallest segment that gets a graph; {@link Integer#MAX_VALUE} turns graphs off
   * @param filterStrategy how a filtered query searches a graph segment; {@link
   *     FilterStrategy#AUTO} chooses per segment
   */
  public record Hnsw(
      int m, int efConstruction, int efSearch, int minRows, FilterStrategy filterStrategy) {
    /** M = 16, efConstruction = 100 (Lucene), efSearch = 100, graphs from 20,000 rows, AUTO. */
    public static final Hnsw DEFAULT =
        new Hnsw(
            HnswBuilder.DEFAULT_M,
            HnswBuilder.DEFAULT_EF_CONSTRUCTION,
            100,
            20_000,
            FilterStrategy.AUTO);

    /** No graphs: every search is exact. */
    public static final Hnsw OFF = DEFAULT.withMinRows(Integer.MAX_VALUE);

    public Hnsw {
      if (m < 2 || efConstruction < 1 || efSearch < 1 || minRows < 1) {
        throw new IllegalArgumentException(
            "m >= 2, efConstruction >= 1, efSearch >= 1, and minRows >= 1 required");
      }
      Objects.requireNonNull(filterStrategy, "filterStrategy");
    }

    /** These settings with another search beam. */
    public Hnsw withEfSearch(int newEfSearch) {
      return new Hnsw(m, efConstruction, newEfSearch, minRows, filterStrategy);
    }

    /** These settings with another smallest graph segment. */
    public Hnsw withMinRows(int newMinRows) {
      return new Hnsw(m, efConstruction, efSearch, newMinRows, filterStrategy);
    }

    /** These settings with another filter strategy. */
    public Hnsw withFilterStrategy(FilterStrategy newStrategy) {
      return new Hnsw(m, efConstruction, efSearch, minRows, newStrategy);
    }
  }

  /**
   * How a filtered query searches a segment that has a graph (ADR-0004, decision 6). The others
   * exist to measure; {@link #AUTO} is the default.
   */
  public enum FilterStrategy {
    /** {@link #EXACT} below a sampled selectivity of 3%, else {@link #IN_GRAPH} (measured). */
    AUTO,
    /** Scan every row; decode metadata only for rows that can enter the top k. */
    EXACT,
    /** Traverse the graph; collect only matching rows; exact scan when it visits too many. */
    IN_GRAPH,
    /** Graph search for more candidates, then filter them; exact scan when too few match. */
    POST_FILTER
  }

  /** When a write is forced to disk (ADR-0001 decision 1). */
  public enum Durability {
    /** A write is forced, and visible to search, before it returns. */
    REQUEST,
    /**
     * A write returns after its WAL append. A background thread forces the WAL and applies the
     * waiting writes at each sync interval. A crash or a power loss can lose the writes of the last
     * interval; recovery keeps the writes up to the first lost one, and never a later one. Search
     * sees a write after the next drain. {@link #get} sees it at once, without a drain; {@link
     * #size} drains first.
     */
    INTERVAL
  }

  /** Vector storage of the segments (ADR-0005). The memtable always holds float32. */
  public enum Storage {
    /** Float32 vectors only; search scans them. */
    FLOAT32,
    /** Int8 codes and float32 vectors; search scans the codes, then reranks with float32. */
    INT8
  }

  /** Test hook: called at each crash point of the write path. It may throw to simulate a crash. */
  @FunctionalInterface
  interface FaultInjector {
    void at(CrashPoint point) throws IOException;
  }

  /** The crash points that ADR-0001 requires a test for. */
  enum CrashPoint {
    /** The WAL frame is forced; the records table and memtable are not written. */
    AFTER_WAL_SYNC,
    /** The new segment file is written and forced; nothing is committed. */
    AFTER_SEGMENT_WRITE,
    /** New deleted-rows files and the directory are forced; nothing is committed. */
    BEFORE_COMMIT,
    /** The manifest is committed; the old WAL and deleted-rows files are not deleted. */
    AFTER_COMMIT,
    /** The merged segment file is written and forced; the compaction is not committed. */
    AFTER_COMPACTION_WRITE,
    /** The compaction is committed; the input segment files are not deleted. */
    AFTER_COMPACTION_COMMIT
  }

  /** A pinned snapshot. For tests. */
  interface Pin extends Closeable {}

  /** Default candidates per list of hybrid search (ADR-0006). */
  public static final int DEFAULT_CANDIDATE_K = 100;

  static final String DB_FILE = "collection.db";
  private static final String DIM_KEY = "dim";
  private static final String METRIC_KEY = "metric";
  private static final String STORAGE_KEY = "storage";

  /** Durability of the last open; it tells recovery how the newest WAL file was written. */
  private static final String DURABILITY_KEY = "wal_durability";

  private final Path dir;
  private final int dim;
  private final Metric metric;
  private final Options options;
  private final RecordStore store;
  private final FaultInjector faults;

  /** Held by every writer, and by reads of the records table. */
  private final Lock writer = new ReentrantLock();

  /** Guards the memtable vectors and the publication of {@link #current}. */
  private final ReentrantReadWriteLock state = new ReentrantReadWriteLock();

  /** What a new search sees. Replaced, never changed. Guarded by {@link #state}. */
  private Snapshot current;

  /** Memtable: newest vectors and metadata of upserted IDs. Changed under the state write lock. */
  private VectorCollection memVectors;

  // Writer-only state.
  private Manifest manifest;
  private final LinkedHashMap<String, Long> memSequences = new LinkedHashMap<>();
  private final List<Path> walFiles = new ArrayList<>();
  private @Nullable WalWriter wal;
  private long nextSequence;

  /** Batches appended to the WAL and not yet drained (forced and applied). */
  private final List<WalBatch> undrained = new ArrayList<>();

  private int undrainedOps;

  /** The newest undrained operation of each ID, so reads need no drain. */
  private final Map<String, WalOperation> undrainedById = new HashMap<>();

  private @Nullable ScheduledExecutorService syncer;

  private volatile boolean closed;
  private volatile @Nullable Exception failure;

  /** A mapped segment, shared by snapshots. Unmapped when the last reference is released. */
  private static final class SegmentRef {
    final Segment segment;
    final Path file;
    private final AtomicInteger refs = new AtomicInteger(1); // the collection's own reference
    private volatile boolean deleteFile;

    SegmentRef(Segment segment, Path file) {
      this.segment = segment;
      this.file = file;
    }

    void acquire() {
      if (refs.getAndIncrement() <= 0) {
        throw new IllegalStateException("segment " + segment.id() + " is already closed");
      }
    }

    void release() throws IOException {
      if (refs.decrementAndGet() == 0) {
        segment.close();
        if (deleteFile) {
          Files.deleteIfExists(file);
        }
      }
    }

    /** Drops the collection's reference; the file goes when the last snapshot releases it. */
    void retire() throws IOException {
      deleteFile = true;
      release();
    }
  }

  /** One segment as a snapshot sees it. The bit sets are never changed after publication. */
  private record SegmentView(SegmentRef ref, DeletedRows deleted, BitSet pending) {
    long id() {
      return ref.segment.id();
    }

    boolean isLive(int row) {
      return !deleted.isDeleted(row) && !pending.get(row);
    }
  }

  /** The memtable and the segment views that one search uses. */
  private record Snapshot(VectorCollection memtable, List<SegmentView> segments) {
    Snapshot {
      segments = List.copyOf(segments);
    }

    void acquire() {
      int done = 0;
      try {
        for (SegmentView v : segments) {
          v.ref.acquire();
          done++;
        }
      } catch (RuntimeException e) {
        for (int i = 0; i < done; i++) {
          try {
            segments.get(i).ref.release();
          } catch (IOException releaseFailure) {
            e.addSuppressed(releaseFailure);
          }
        }
        throw e;
      }
    }

    void release() throws IOException {
      IOException first = null;
      for (SegmentView v : segments) {
        try {
          v.ref.release();
        } catch (IOException e) {
          if (first == null) {
            first = e;
          } else {
            first.addSuppressed(e);
          }
        }
      }
      if (first != null) {
        throw first;
      }
    }
  }

  private DurableCollection(
      Path dir,
      int dim,
      Metric metric,
      Options options,
      RecordStore store,
      Manifest manifest,
      FaultInjector faults) {
    this.dir = dir;
    this.faults = faults;
    this.dim = dim;
    this.metric = metric;
    this.options = options;
    this.store = store;
    this.manifest = manifest;
    this.memVectors = newMemtable();
    this.current = new Snapshot(memVectors, List.of());
  }

  /** Opens or creates a collection with the default options. */
  public static DurableCollection open(Path dir, int dim, Metric metric) throws IOException {
    return open(dir, dim, metric, Options.defaults());
  }

  /**
   * Opens the collection in {@code dir}, or creates it when the directory has none. Recovers the
   * state of the last acknowledged write.
   *
   * @throws IllegalArgumentException if an existing collection has another dimension or metric
   * @throws IOException if a file cannot be read, or a file is corrupt
   */
  public static DurableCollection open(Path dir, int dim, Metric metric, Options options)
      throws IOException {
    return open(dir, dim, metric, options, point -> {});
  }

  static DurableCollection open(
      Path dir, int dim, Metric metric, Options options, FaultInjector faults) throws IOException {
    Objects.requireNonNull(dir, "dir");
    Objects.requireNonNull(metric, "metric");
    Objects.requireNonNull(options, "options");
    if (dim < 1) {
      throw new IllegalArgumentException("dim must be at least 1");
    }
    Files.createDirectories(dir);
    RecordStore store = RecordStore.open(dir.resolve(DB_FILE));
    DurableCollection c = null;
    try {
      checkSettings(store, dim, metric, options.storage());
      c = new DurableCollection(dir, dim, metric, options, store, store.readManifest(), faults);
      c.writer.lock();
      try {
        c.recover();
      } finally {
        c.writer.unlock();
      }
      if (options.durability() == Durability.INTERVAL) {
        c.startSyncer();
      }
      return c;
    } catch (IOException | RuntimeException e) {
      try {
        if (c != null) {
          c.closeFiles();
        } else {
          store.close();
        }
      } catch (IOException closeFailure) {
        e.addSuppressed(closeFailure);
      }
      throw e;
    }
  }

  private static void checkSettings(RecordStore store, int dim, Metric metric, Storage storage)
      throws IOException {
    Optional<String> storedDim = store.setting(DIM_KEY);
    if (storedDim.isEmpty()) {
      store.putSettings(
          Map.of(
              DIM_KEY,
              Integer.toString(dim),
              METRIC_KEY,
              metric.name(),
              STORAGE_KEY,
              storage.name()));
      return;
    }
    String storedMetric = store.setting(METRIC_KEY).orElse("");
    // Collections created before the storage setting existed are float32.
    String storedStorage = store.setting(STORAGE_KEY).orElse(Storage.FLOAT32.name());
    if (!storedDim.get().equals(Integer.toString(dim))
        || !storedMetric.equals(metric.name())
        || !storedStorage.equals(storage.name())) {
      throw new IllegalArgumentException(
          "collection has dim "
              + storedDim.get()
              + ", metric "
              + storedMetric
              + ", and storage "
              + storedStorage
              + "; not "
              + dim
              + ", "
              + metric
              + ", and "
              + storage
              + ". A change of storage needs a rebuild of the collection.");
    }
  }

  private void recover() throws IOException {
    Set<String> listed = manifest.fileNames();
    try (Stream<Path> files = Files.list(dir)) {
      for (Path p : files.toList()) {
        String name = p.getFileName().toString();
        if (Manifest.isDataFile(name) && !listed.contains(name)) {
          Files.delete(p); // written by a flush or compaction that did not commit
        }
      }
    }
    List<SegmentView> views = new ArrayList<>();
    for (Manifest.SegmentEntry e : manifest.segments()) {
      views.add(openSegment(e));
    }
    publish(new Snapshot(memVectors, views));

    long flushed = manifest.flushedSequence();
    long last = flushed;
    long previous = 0;
    List<Path> logs = WalReader.listFiles(dir);
    // Only the newest WAL file can have a tail written after its last force: a flush drains
    // before it starts a new file.
    boolean lastWasInterval =
        store.setting(DURABILITY_KEY).orElse("").equals(Durability.INTERVAL.name());
    for (Path file : logs) {
      boolean newest = file.equals(logs.getLast());
      WalReader.Result r =
          WalReader.replay(
              file,
              previous,
              true,
              newest && lastWasInterval
                  ? WalReader.Recovery.POINT_IN_TIME
                  : WalReader.Recovery.TORN_TAIL,
              (first, count, payload) -> {
                if (first > flushed) {
                  List<WalOperation> ops = WalBatchCodec.decode(payload, count);
                  applyDurable(List.of(new WalBatch(first, ops)), false);
                }
              });
      previous = r.lastSequence();
      last = Math.max(last, r.lastSequence());
      if (r.frames() == 0 || r.lastSequence() <= flushed) {
        // Empty (an open with no writes), or every operation in it is in a segment. An empty file
        // must go: the next WAL file of this open gets the same first sequence number.
        Files.delete(file);
      } else {
        walFiles.add(file);
      }
    }
    long applied = store.maxSequence();
    if (applied > last) {
      // A drained batch is forced before its records-table write, so the WAL must hold it.
      throw new IOException(
          "the records table holds sequence "
              + applied
              + ", but the WAL ends at "
              + last
              + ": forced WAL frames are missing or corrupt");
    }
    nextSequence = last + 1;
    publish(withPending(current.segments(), store.staleRows(), true));
    // Recorded before the first append of this open, so the next recovery reads it.
    store.replaceSetting(DURABILITY_KEY, options.durability().name());
    startWal();
    if (memSequences.size() >= options.memtableLimit()) {
      flushMemtable();
    }
  }

  private SegmentView openSegment(Manifest.SegmentEntry e) throws IOException {
    Path file = dir.resolve(Segment.fileName(e.id()));
    Segment s = Segment.open(file, e.id());
    try {
      if (s.dim() != dim || s.rows() != e.rows()) {
        throw new IOException("segment " + e.id() + " does not match the manifest");
      }
      DeletedRows deleted =
          e.deleteGeneration() == 0
              ? DeletedRows.none(e.rows())
              : DeletedRows.read(dir, e.id(), e.deleteGeneration(), e.rows());
      return new SegmentView(new SegmentRef(s, file), deleted, new BitSet());
    } catch (IOException | RuntimeException ex) {
      s.close();
      throw ex;
    }
  }

  private void startSyncer() {
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("vectordb-wal-sync-", 0).daemon().factory());
    long nanos = options.syncInterval().toNanos();
    // The task catches its own errors (they go to failure), so the future never holds one.
    var _ = s.scheduleWithFixedDelay(this::drainInBackground, nanos, nanos, TimeUnit.NANOSECONDS);
    syncer = s;
  }

  /** Stops the background drain and waits for a running one. The writer lock must not be held. */
  private void stopSyncer() throws IOException {
    ScheduledExecutorService s = syncer;
    if (s == null) {
      return;
    }
    s.shutdown();
    try {
      if (!s.awaitTermination(1, TimeUnit.MINUTES)) {
        throw new IOException("background WAL sync did not stop");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while the background WAL sync stops", e);
    }
  }

  private void startWal() throws IOException {
    WalWriter w = WalWriter.create(dir, nextSequence);
    wal = w;
    walFiles.add(w.file());
  }

  private VectorCollection newMemtable() {
    // Cosine vectors are normalized once, before the WAL, so the memtable scores them by dot.
    return new VectorCollection(dim, metric == Metric.COSINE ? Metric.DOT : metric);
  }

  // ----- public API -------------------------------------------------------

  public int dim() {
    return dim;
  }

  public Metric metric() {
    return metric;
  }

  /** The directory of this collection. */
  public Path directory() {
    return dir;
  }

  /** Number of live records. */
  public long size() throws IOException {
    writer.lock();
    try {
      checkUsable();
      drain();
      return store.count();
    } finally {
      writer.unlock();
    }
  }

  /**
   * Inserts or replaces records. The batch is validated first; if a record is invalid, nothing is
   * written. When this method returns, the batch is durable with {@link Durability#REQUEST}, and
   * appended to the WAL with {@link Durability#INTERVAL}.
   *
   * @throws IllegalArgumentException if a record has an empty ID, a vector of the wrong dimension
   *     or with NaN or infinity, or metadata of an unsupported type
   */
  public void upsert(Collection<VectorRecord> records) throws IOException {
    List<WalOperation> ops = new ArrayList<>(records.size());
    for (VectorRecord r : records) {
      Objects.requireNonNull(r, "record");
      checkId(r.id());
      checkVector(r.vector(), "vector of record " + r.id());
      float[] v = r.vector().clone();
      if (metric == Metric.COSINE) {
        VectorMath.normalizeInPlace(v);
      }
      ops.add(new WalOperation.Upsert(r.id(), v, r.metadata(), r.text()));
    }
    writer.lock();
    try {
      checkUsable();
      write(ops);
    } finally {
      writer.unlock();
    }
  }

  /**
   * Deletes records by ID. Unknown IDs are ignored. When this method returns, the delete is durable
   * with {@link Durability#REQUEST}, and appended to the WAL with {@link Durability#INTERVAL}.
   *
   * @return the number of IDs that had a live record
   */
  public int delete(Collection<String> ids) throws IOException {
    Set<String> unique = new LinkedHashSet<>(ids);
    for (String id : unique) {
      checkId(id);
    }
    writer.lock();
    try {
      checkUsable();
      List<WalOperation> ops = new ArrayList<>();
      for (String id : unique) {
        if (isLive(id)) {
          ops.add(new WalOperation.Delete(id));
        }
      }
      write(ops);
      return ops.size();
    } finally {
      writer.unlock();
    }
  }

  /** Returns the newest version of a record. For cosine collections the vector is unit length. */
  public Optional<VectorRecord> get(String id) throws IOException {
    Objects.requireNonNull(id, "id");
    writer.lock();
    try {
      checkUsable();
      WalOperation pending = undrainedById.get(id);
      if (pending != null) {
        return switch (pending) {
          case WalOperation.Upsert u ->
              Optional.of(new VectorRecord(id, u.vector().clone(), u.metadata(), u.text()));
          case WalOperation.Delete d -> Optional.empty();
        };
      }
      if (memSequences.containsKey(id)) {
        return memVectors.get(id);
      }
      Optional<RecordStore.StoredRecord> stored = store.get(id);
      if (stored.isEmpty()) {
        return Optional.empty();
      }
      RecordStore.Location loc =
          Objects.requireNonNull(stored.get().location(), "flushed record without a location");
      // The writer lock keeps the segment mapped: only a writer retires a segment.
      float[] v = view(current.segments(), loc.segment()).ref.segment.vector(loc.row());
      return Optional.of(new VectorRecord(id, v, stored.get().metadata(), stored.get().text()));
    } finally {
      writer.unlock();
    }
  }

  /**
   * How {@link #searchHybrid} fuses the vector and keyword lists (ADR-0006).
   *
   * @param rrfK the RRF constant {@code k}, at least 1
   * @param candidateK results taken from each list, at least the requested {@code k}
   * @param vectorWeight RRF weight of the vector list, finite and not negative
   * @param keywordWeight RRF weight of the keyword list, finite and not negative
   */
  public record Fusion(int rrfK, int candidateK, double vectorWeight, double keywordWeight) {

    /** RRF k = 60, 100 candidates from each list, equal weights. */
    public static final Fusion DEFAULT = new Fusion(Rrf.DEFAULT_K, DEFAULT_CANDIDATE_K, 1, 1);

    public Fusion {
      if (rrfK < 1 || candidateK < 1) {
        throw new IllegalArgumentException("rrfK and candidateK must be at least 1");
      }
      if (!(vectorWeight >= 0 && Double.isFinite(vectorWeight))
          || !(keywordWeight >= 0 && Double.isFinite(keywordWeight))) {
        throw new IllegalArgumentException("weights must be finite and not negative");
      }
    }

    public Fusion withRrfK(int rrfK) {
      return new Fusion(rrfK, candidateK, vectorWeight, keywordWeight);
    }

    public Fusion withCandidateK(int candidateK) {
      return new Fusion(rrfK, candidateK, vectorWeight, keywordWeight);
    }

    public Fusion withWeights(double vectorWeight, double keywordWeight) {
      return new Fusion(rrfK, candidateK, vectorWeight, keywordWeight);
    }
  }

  /**
   * Hybrid search (ADR-0006): the top {@code candidateK} of vector search and of keyword search,
   * fused with weighted Reciprocal Rank Fusion. Scores are fused RRF scores. Both lists apply
   * {@code filter}. The two searches run one after the other, so a write between them can be in one
   * list and not the other.
   */
  public List<Hit> searchHybrid(
      float[] vector,
      String text,
      int k,
      @Nullable Predicate<Map<String, Object>> filter,
      Fusion fusion)
      throws IOException {
    if (k < 1 || fusion.candidateK() < k) {
      throw new IllegalArgumentException("k >= 1 and candidateK >= k required");
    }
    List<Hit> byVector = search(vector, fusion.candidateK(), filter);
    List<Hit> byKeyword = searchKeyword(text, fusion.candidateK(), filter);
    return Rrf.fuse(
        List.of(byVector, byKeyword),
        new double[] {fusion.vectorWeight(), fusion.keywordWeight()},
        fusion.rrfK(),
        k);
  }

  /** {@link #searchHybrid} with {@link Fusion#DEFAULT}, and at least {@code k} candidates. */
  public List<Hit> searchHybrid(
      float[] vector, String text, int k, @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    Fusion f = Fusion.DEFAULT;
    return searchHybrid(vector, text, k, filter, f.withCandidateK(Math.max(k, f.candidateK())));
  }

  /**
   * Keyword search (BM25, ADR-0006) over the text of live records that pass {@code filter} (or all
   * when it is null). Scores are FTS5 {@code bm25()} negated, so higher is better; results are
   * sorted best first. Each term of {@code query} is matched literally, and a record matches when
   * it contains any term. Records without text never match. Like vector search, it sees a write
   * with {@link Durability#INTERVAL} after the next drain.
   *
   * <p>The keyword index is in SQLite, so this call takes the writer lock.
   */
  public List<Hit> searchKeyword(
      String query, int k, @Nullable Predicate<Map<String, Object>> filter) throws IOException {
    Objects.requireNonNull(query, "query");
    if (k < 1) {
      throw new IllegalArgumentException("k must be at least 1");
    }
    writer.lock();
    try {
      checkUsable();
      List<RecordStore.KeywordHit> found =
          store.keyword(
              query,
              k,
              filter == null ? meta -> true : meta -> filter.test(MetadataCodec.decode(meta)));
      List<Hit> hits = new ArrayList<>(found.size());
      for (RecordStore.KeywordHit h : found) {
        hits.add(new Hit(h.id(), (float) h.score(), MetadataCodec.decode(h.metadata())));
      }
      return hits;
    } finally {
      writer.unlock();
    }
  }

  /**
   * Exact top-k search over live records that pass {@code filter} (or all records when {@code
   * filter} is null). Results are sorted best first. Runs while writes, flushes, and compactions go
   * on, on one consistent snapshot.
   */
  public List<Hit> search(float[] query, int k, @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    if (k < 1) {
      throw new IllegalArgumentException("k must be at least 1");
    }
    checkVector(query, "query");
    float[] q = query.clone();
    if (metric == Metric.COSINE) {
      VectorMath.normalizeInPlace(q);
    }
    float qq = VectorMath.dot(q, q);

    Snapshot snap;
    List<Hit> memHits;
    Lock read = state.readLock();
    read.lock();
    try {
      checkUsable();
      snap = current;
      memHits = snap.memtable().search(q, k, filter);
      snap.acquire();
    } finally {
      read.unlock();
    }
    try {
      return searchSegments(snap, memHits, q, qq, k, filter);
    } finally {
      snap.release();
    }
  }

  /**
   * Scores the segments of a snapshot and merges the result with the memtable hits.
   *
   * <p>With {@link Storage#INT8}, the scan reads int8 codes and keeps the best {@code k *
   * oversample} rows; then those rows are rescored with their float32 vectors (rerank). With
   * oversample 0, the int8 scores are the result.
   */
  private List<Hit> searchSegments(
      Snapshot snap,
      List<Hit> memHits,
      float[] q,
      float qq,
      int k,
      @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    boolean l2 = metric == Metric.L2;
    boolean int8 = options.storage() == Storage.INT8;
    int poolSize =
        int8 && options.oversample() > 0
            ? (int) Math.min(Integer.MAX_VALUE, (long) k * options.oversample())
            : k;
    // Candidates with approximate (int8) scores, reranked below.
    PriorityQueue<Candidate> pool =
        new PriorityQueue<>(Comparator.comparingDouble(Candidate::score));
    // Graph hits, with exact float32 scores.
    List<Candidate> graphHits = new ArrayList<>();
    float[] block = new float[VectorCollection.BLOCK_ROWS];
    for (SegmentView v : snap.segments()) {
      Segment seg = v.ref.segment;
      HnswGraph graph = seg.graph();
      if (graph != null && seg.rows() >= options.hnsw().minRows()) {
        if (!searchGraph(v, graph, q, qq, l2, k, filter, graphHits)) {
          scanSegment(v, q, qq, l2, int8, filter, pool, poolSize, block);
        }
      } else {
        scanSegment(v, q, qq, l2, int8, filter, pool, poolSize, block);
      }
    }

    PriorityQueue<Candidate> heap =
        new PriorityQueue<>(Comparator.comparingDouble(Candidate::score));
    for (Hit h : memHits) {
      offer(heap, k, new Candidate(h.score(), h, null, 0));
    }
    for (Candidate c : graphHits) {
      offer(heap, k, c);
    }
    boolean rerank = int8 && options.oversample() > 0;
    float[] one = new float[1];
    for (Candidate c : pool) {
      SegmentView v = Objects.requireNonNull(c.segment());
      if (rerank && v.ref.segment.hasCodes()) {
        v.ref.segment.scoreRows(q, qq, l2, c.row(), 1, one);
        offer(heap, k, new Candidate(one[0], null, v, c.row()));
      } else {
        offer(heap, k, c);
      }
    }

    List<Candidate> best = new ArrayList<>(heap);
    best.sort(Comparator.comparingDouble(Candidate::score).reversed());
    List<Hit> hits = new ArrayList<>(best.size());
    for (Candidate c : best) {
      Hit memHit = c.memHit();
      if (memHit != null) {
        hits.add(memHit);
      } else {
        Segment s = Objects.requireNonNull(c.segment()).ref.segment;
        hits.add(
            new Hit(
                s.recordId(c.row()), c.score(), MetadataCodec.decode(s.metadataBytes(c.row()))));
      }
    }
    return hits;
  }

  /** Rows sampled per segment to estimate the selectivity of a filter. */
  static final int FILTER_SAMPLE_ROWS = 256;

  /**
   * AUTO scans exactly when the sampled selectivity is below 3%, and filters in the graph above it.
   * Measured on SIFT-1M (`benchmarks/reports/filtered-search.md`): exact search costs the same at
   * every selectivity (about 70 ms); in-graph filtering costs 78 ms at 2% and 41 ms at 5%.
   */
  static final double AUTO_EXACT_BELOW = 0.03;

  /**
   * In-graph filtering stops after scoring {@code rows / 4} rows. One visit costs a random vector
   * read and a metadata decode, several times one row of a sequential scan.
   */
  static final int IN_GRAPH_VISIT_DIVISOR = 4;

  /** Post-filtering asks for {@code k / selectivity} candidates times this factor. */
  static final double POST_FILTER_MARGIN = 1.5;

  /**
   * Searches a graph segment, without a filter or with the filter strategy (ADR-0004 decision 6).
   * Adds exact-score hits to {@code out}.
   *
   * @return false when the caller must scan the segment exactly instead
   */
  private boolean searchGraph(
      SegmentView v,
      HnswGraph graph,
      float[] q,
      float qq,
      boolean l2,
      int k,
      @Nullable Predicate<Map<String, Object>> filter,
      List<Candidate> out)
      throws IOException {
    Segment seg = v.ref.segment;
    QueryScorer scorer = row -> seg.score(q, qq, l2, row);
    int ef = options.hnsw().efSearch();
    if (filter == null) {
      addHits(HnswSearcher.search(graph, scorer, v::isLive, k, ef), v, k, null, out);
      return true;
    }
    double selectivity = sampleSelectivity(v, filter);
    long expectedMatches = (long) Math.ceil(selectivity * seg.rows());
    FilterStrategy strategy = options.hnsw().filterStrategy();
    if (strategy == FilterStrategy.AUTO) {
      strategy =
          selectivity < AUTO_EXACT_BELOW || expectedMatches <= k
              ? FilterStrategy.EXACT
              : FilterStrategy.IN_GRAPH;
    }
    try {
      return switch (strategy) {
        case EXACT, AUTO -> false;
        case IN_GRAPH -> filterInGraph(v, graph, scorer, k, ef, filter, expectedMatches, out);
        case POST_FILTER -> postFilter(v, graph, scorer, k, ef, filter, selectivity, out);
      };
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /**
   * In-graph filtering: traverse all rows, collect only matching ones. Falls back to an exact scan
   * when it reaches its visit limit (as Lucene does), or finds fewer matches than expected.
   */
  private static boolean filterInGraph(
      SegmentView v,
      HnswGraph graph,
      QueryScorer scorer,
      int k,
      int ef,
      Predicate<Map<String, Object>> filter,
      long expectedMatches,
      List<Candidate> out) {
    Segment seg = v.ref.segment;
    HnswSearcher.Result r =
        HnswSearcher.search(
            graph,
            scorer,
            row -> v.isLive(row) && matches(seg, row, filter),
            k,
            ef,
            seg.rows() / IN_GRAPH_VISIT_DIVISOR);
    if (!r.complete() || r.size() < Math.min(k, expectedMatches)) {
      return false;
    }
    addHits(r, v, k, null, out);
    return true;
  }

  /** Post-filtering: search for {@code k / selectivity} live rows, then filter them. */
  private static boolean postFilter(
      SegmentView v,
      HnswGraph graph,
      QueryScorer scorer,
      int k,
      int ef,
      Predicate<Map<String, Object>> filter,
      double selectivity,
      List<Candidate> out) {
    int rows = v.ref.segment.rows();
    int wanted =
        (int) Math.min(rows, Math.ceil(k / Math.max(selectivity, 1e-3) * POST_FILTER_MARGIN));
    HnswSearcher.Result r =
        HnswSearcher.search(graph, scorer, v::isLive, wanted, Math.max(ef, wanted));
    return addHits(r, v, k, filter, out) >= k;
  }

  /** Adds up to {@code k} hits of {@code r} that pass {@code filter}; returns how many. */
  private static int addHits(
      HnswSearcher.Result r,
      SegmentView v,
      int k,
      @Nullable Predicate<Map<String, Object>> filter,
      List<Candidate> out) {
    Segment seg = v.ref.segment;
    int added = 0;
    List<Candidate> hits = new ArrayList<>();
    for (int i = 0; i < r.size() && added < k; i++) {
      int row = r.nodes()[i];
      if (filter == null || matches(seg, row, filter)) {
        hits.add(new Candidate(r.scores()[i], null, v, row));
        added++;
      }
    }
    if (filter == null || added >= k) {
      out.addAll(hits);
    }
    return added;
  }

  /**
   * Fraction of a sample of live rows that pass {@code filter}. The sample is random with a seed
   * per segment, so it is repeatable; a fixed stride would alias with periodic data (lesson L22).
   */
  private static double sampleSelectivity(SegmentView v, Predicate<Map<String, Object>> filter)
      throws IOException {
    Segment seg = v.ref.segment;
    int live = 0;
    int pass = 0;
    for (int row : sampleRows(seg.rows(), FILTER_SAMPLE_ROWS, seg.id())) {
      if (v.isLive(row)) {
        live++;
        if (filter.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
          pass++;
        }
      }
    }
    return live == 0 ? 0 : (double) pass / live;
  }

  /** {@code n} rows drawn uniformly (with replacement) from {@code rows}, or all when fewer. */
  static int[] sampleRows(int rows, int n, long seed) {
    if (rows <= n) {
      int[] all = new int[rows];
      Arrays.setAll(all, i -> i);
      return all;
    }
    return new SplittableRandom(seed).ints(n, 0, rows).toArray();
  }

  private static boolean matches(Segment seg, int row, Predicate<Map<String, Object>> filter) {
    try {
      return filter.test(MetadataCodec.decode(seg.metadataBytes(row)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Exact scan of one segment into {@code pool}: float32 scores, or int8 scores for rerank. */
  private static void scanSegment(
      SegmentView v,
      float[] q,
      float qq,
      boolean l2,
      boolean int8,
      @Nullable Predicate<Map<String, Object>> filter,
      PriorityQueue<Candidate> pool,
      int poolSize,
      float[] block)
      throws IOException {
    Segment seg = v.ref.segment;
    float[] prepared = int8 && seg.hasCodes() ? seg.prepareInt8(q) : null;
    int rows = seg.rows();
    for (int start = 0; start < rows; start += block.length) {
      int n = Math.min(block.length, rows - start);
      if (prepared != null) {
        seg.scoreRowsInt8(prepared, qq, l2, start, n, block);
      } else {
        seg.scoreRows(q, qq, l2, start, n, block);
      }
      for (int i = 0; i < n; i++) {
        int row = start + i;
        float s = block[i];
        if (!v.isLive(row) || (pool.size() == poolSize && s <= pool.peek().score())) {
          continue;
        }
        if (filter != null && !filter.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
          continue;
        }
        offer(pool, poolSize, new Candidate(s, null, v, row));
      }
    }
  }

  /**
   * Writes the memtable to a new segment and commits it, with the pending tombstones. Does nothing
   * when the memtable is empty.
   */
  public void flush() throws IOException {
    writer.lock();
    try {
      checkUsable();
      flushMemtable();
    } catch (IOException | RuntimeException e) {
      failure = e;
      throw e;
    } finally {
      writer.unlock();
    }
  }

  /**
   * Runs the compactions that the policy selects, until none is due. A flush also does this.
   *
   * @return the number of compactions run
   */
  public int compact() throws IOException {
    writer.lock();
    try {
      checkUsable();
      drain();
      return compactWhileDue();
    } catch (IOException | RuntimeException e) {
      failure = e;
      throw e;
    } finally {
      writer.unlock();
    }
  }

  /**
   * Closes the collection. Segments that a running search uses stay mapped until that search ends.
   */
  @Override
  public void close() throws IOException {
    try {
      stopSyncer();
    } finally {
      closeUnderWriterLock();
    }
  }

  private void closeUnderWriterLock() throws IOException {
    writer.lock();
    try {
      if (closed) {
        return;
      }
      try {
        if (failure == null) {
          drain(); // applies acknowledged writes; the WAL keeps them in any case
        }
      } finally {
        Lock w = state.writeLock();
        w.lock();
        try {
          closed = true; // no search acquires a snapshot after this
        } finally {
          w.unlock();
        }
        closeFiles();
      }
    } finally {
      writer.unlock();
    }
  }

  // ----- write path (writer lock held) ------------------------------------

  private void write(List<WalOperation> ops) throws IOException {
    if (ops.isEmpty()) {
      return;
    }
    byte[] payload = WalBatchCodec.encode(ops); // rejects bad metadata before any write
    WalBatch batch = new WalBatch(nextSequence, ops);
    try {
      Objects.requireNonNull(wal, "wal").append(batch.firstSequence(), ops.size(), payload);
      nextSequence += ops.size();
      undrained.add(batch);
      undrainedOps += ops.size();
      for (WalOperation op : ops) {
        undrainedById.put(op.id(), op);
      }
      if (options.durability() == Durability.REQUEST || undrainedOps >= options.memtableLimit()) {
        drain(); // the limit bounds the memory of undrained batches
      }
      if (memSequences.size() >= options.memtableLimit()) {
        flushMemtable();
      }
    } catch (IOException | RuntimeException e) {
      failure = e;
      throw e;
    }
  }

  /**
   * Forces the WAL, then applies the undrained batches to the records table (one transaction) and
   * the memtable. Writer lock held.
   */
  private void drain() throws IOException {
    if (undrained.isEmpty()) {
      return;
    }
    try {
      Objects.requireNonNull(wal, "wal").sync(); // durable from here; recovery replays it
      faults.at(CrashPoint.AFTER_WAL_SYNC);
      applyDurable(undrained, true);
      undrained.clear();
      undrainedOps = 0;
      undrainedById.clear();
    } catch (IOException | RuntimeException e) {
      failure = e;
      throw e;
    }
  }

  /** Background drain of {@link Durability#INTERVAL}. An error makes the collection unusable. */
  private void drainInBackground() {
    writer.lock();
    try {
      if (!closed && failure == null) {
        drain();
      }
    } catch (IOException | RuntimeException e) {
      // drain() stored the error in failure; the next call reports it
    } catch (Error e) {
      failure = new IOException("background WAL sync failed", e);
      throw e;
    } finally {
      writer.unlock();
    }
  }

  /**
   * Applies durable batches to the records table and the memtable.
   *
   * @param markStale look up and publish the new pending tombstones now (false during WAL replay,
   *     which loads them all at the end)
   */
  private void applyDurable(List<WalBatch> batches, boolean markStale) throws IOException {
    store.apply(batches);
    List<RecordStore.Location> stale = new ArrayList<>();
    if (markStale) {
      for (WalBatch b : batches) {
        for (WalOperation op : b.operations()) {
          store.staleRow(op.id()).ifPresent(stale::add);
        }
      }
    }
    Lock w = state.writeLock();
    w.lock();
    try {
      for (WalBatch b : batches) {
        long seq = b.firstSequence();
        for (WalOperation op : b.operations()) {
          switch (op) {
            case WalOperation.Upsert u ->
                memVectors.upsert(
                    List.of(new VectorRecord(u.id(), u.vector(), u.metadata(), u.text())));
            case WalOperation.Delete d -> memVectors.delete(List.of(d.id()));
          }
          memSequences.put(op.id(), seq);
          seq++;
        }
      }
      if (!stale.isEmpty()) {
        current = withPending(current.segments(), stale, false);
      }
    } finally {
      w.unlock();
    }
  }

  private void flushMemtable() throws IOException {
    drain(); // the old WAL file must be fully forced before the next one starts
    if (memSequences.isEmpty()) {
      return;
    }
    // Only this writer changes the memtable, so it is frozen while the writer lock is held.
    long segmentId = manifest.nextSegmentId();
    List<String> ids = new ArrayList<>();
    List<Long> seqs = new ArrayList<>();
    for (Map.Entry<String, Long> e : memSequences.entrySet()) {
      if (memVectors.get(e.getKey()).isPresent()) {
        ids.add(e.getKey());
        seqs.add(e.getValue());
      }
    }
    int rows = ids.size();
    List<Manifest.SegmentEntry> added = new ArrayList<>();
    List<Manifest.RecordLocation> locations = new ArrayList<>();
    if (rows > 0) {
      float[] vectors = new float[rows * dim];
      String[] idArray = new String[rows];
      long[] seqArray = new long[rows];
      byte[][] meta = new byte[rows][];
      for (int r = 0; r < rows; r++) {
        VectorRecord rec = memVectors.get(ids.get(r)).orElseThrow();
        System.arraycopy(rec.vector(), 0, vectors, r * dim, dim);
        idArray[r] = rec.id();
        seqArray[r] = seqs.get(r);
        meta[r] = MetadataCodec.encode(rec.metadata());
        locations.add(new Manifest.RecordLocation(rec.id(), seqArray[r], segmentId, r));
      }
      SegmentWriter.write(
          dir.resolve(Segment.fileName(segmentId)),
          segmentId,
          dim,
          rows,
          vectors,
          idArray,
          seqArray,
          meta,
          options.storage() == Storage.INT8,
          buildGraph(vectors, rows));
      added.add(new Manifest.SegmentEntry(segmentId, rows, 0, 0));
      faults.at(CrashPoint.AFTER_SEGMENT_WRITE);
    }

    List<Manifest.DeleteGeneration> generations = new ArrayList<>();
    Map<Long, DeletedRows> newDeleted = new HashMap<>();
    for (SegmentView v : current.segments()) {
      if (v.pending().isEmpty()) {
        continue;
      }
      long id = v.id();
      long gen = manifest.segment(id).orElseThrow().deleteGeneration() + 1;
      DeletedRows d = v.deleted().with(v.pending().stream().toArray());
      d.write(dir, id, gen);
      generations.add(new Manifest.DeleteGeneration(id, gen, d.count()));
      newDeleted.put(id, d);
    }
    FileSync.forceDirectory(dir);
    faults.at(CrashPoint.BEFORE_COMMIT);

    Manifest previous = manifest;
    manifest =
        store.commit(
            new Manifest.Commit(added, List.of(), generations, locations, nextSequence - 1));
    faults.at(CrashPoint.AFTER_COMMIT);

    // Committed. Publish the new state, then remove files that are no longer used.
    SegmentView fresh = rows > 0 ? openSegment(manifest.segment(segmentId).orElseThrow()) : null;
    Lock w = state.writeLock();
    w.lock();
    try {
      List<SegmentView> views = new ArrayList<>();
      for (SegmentView v : current.segments()) {
        DeletedRows d = newDeleted.get(v.id());
        views.add(d == null ? v : new SegmentView(v.ref(), d, new BitSet()));
      }
      if (fresh != null) {
        views.add(fresh);
      }
      memVectors = newMemtable();
      current = new Snapshot(memVectors, views);
    } finally {
      w.unlock();
    }
    memSequences.clear();
    for (Manifest.DeleteGeneration g : generations) {
      long old = previous.segment(g.segment()).orElseThrow().deleteGeneration();
      if (old > 0) {
        // Snapshots hold the deleted rows in memory, so the old file can go now.
        Files.deleteIfExists(dir.resolve(DeletedRows.fileName(g.segment(), old)));
      }
    }
    Objects.requireNonNull(wal, "wal").close();
    wal = null;
    for (Path f : walFiles) {
      Files.deleteIfExists(f);
    }
    walFiles.clear();
    startWal();
    compactWhileDue();
  }

  /**
   * The HNSW graph of a new segment, or null when it is below {@link Hnsw#minRows}. Scores use the
   * float32 vectors (already unit length for cosine) with the collection metric.
   */
  private @Nullable OnHeapHnswGraph buildGraph(float[] vectors, int rows) {
    Hnsw h = options.hnsw();
    if (rows < h.minRows()) {
      return null;
    }
    NodeScorer scorer =
        metric == Metric.L2
            ? (a, b) -> {
              float s = 0f;
              for (int j = 0, ai = a * dim, bi = b * dim; j < dim; j++) {
                float d = vectors[ai + j] - vectors[bi + j];
                s += d * d;
              }
              return -s;
            }
            : (a, b) -> {
              float s = 0f;
              for (int j = 0, ai = a * dim, bi = b * dim; j < dim; j++) {
                s += vectors[ai + j] * vectors[bi + j];
              }
              return s;
            };
    return HnswBuilder.build(rows, scorer, h.m(), h.efConstruction(), HnswBuilder.DEFAULT_SEED);
  }

  private int compactWhileDue() throws IOException {
    int runs = 0;
    while (true) {
      List<Long> selected =
          CompactionPolicy.select(
              manifest.segments(), options.memtableLimit(), options.segmentsPerTier());
      if (selected.isEmpty()) {
        return runs;
      }
      compact(selected);
      runs++;
    }
  }

  /**
   * Merges the selected segments into one new segment without their deleted rows. Rows with a
   * pending tombstone are copied; their records-table location moves with them, so the pending
   * tombstones are rebuilt on the new rows.
   */
  private void compact(List<Long> selected) throws IOException {
    List<SegmentView> inputs = new ArrayList<>();
    int rows = 0;
    for (long id : selected) {
      SegmentView v = view(current.segments(), id);
      inputs.add(v);
      rows += v.ref().segment.rows() - v.deleted().count();
    }
    long segmentId = manifest.nextSegmentId();
    float[] vectors = new float[rows * dim];
    String[] ids = new String[rows];
    long[] seqs = new long[rows];
    byte[][] meta = new byte[rows][];
    List<Manifest.RecordLocation> locations = new ArrayList<>(rows);
    int out = 0;
    for (SegmentView v : inputs) {
      Segment seg = v.ref().segment;
      for (int r = 0; r < seg.rows(); r++) {
        if (v.deleted().isDeleted(r)) {
          continue;
        }
        System.arraycopy(seg.vector(r), 0, vectors, out * dim, dim);
        ids[out] = seg.recordId(r);
        seqs[out] = seg.sequence(r);
        meta[out] = seg.metadataBytes(r);
        locations.add(new Manifest.RecordLocation(ids[out], seqs[out], segmentId, out));
        out++;
      }
    }
    List<Manifest.SegmentEntry> added = new ArrayList<>();
    if (rows > 0) {
      SegmentWriter.write(
          dir.resolve(Segment.fileName(segmentId)),
          segmentId,
          dim,
          rows,
          vectors,
          ids,
          seqs,
          meta,
          options.storage() == Storage.INT8,
          buildGraph(vectors, rows));
      added.add(new Manifest.SegmentEntry(segmentId, rows, 0, 0));
    }
    faults.at(CrashPoint.AFTER_COMPACTION_WRITE);
    FileSync.forceDirectory(dir);

    Manifest previous = manifest;
    manifest = store.commit(new Manifest.Commit(added, selected, List.of(), locations, 0));
    faults.at(CrashPoint.AFTER_COMPACTION_COMMIT);

    // Committed. Publish the new segment list, then retire the inputs.
    SegmentView fresh = rows > 0 ? openSegment(manifest.segment(segmentId).orElseThrow()) : null;
    List<RecordStore.Location> stale = store.staleRows();
    Set<Long> removed = new HashSet<>(selected);
    Lock w = state.writeLock();
    w.lock();
    try {
      List<SegmentView> views = new ArrayList<>();
      for (SegmentView v : current.segments()) {
        if (!removed.contains(v.id())) {
          views.add(v);
        }
      }
      if (fresh != null) {
        views.add(fresh);
      }
      current = withPending(views, stale, true);
    } finally {
      w.unlock();
    }
    for (SegmentView v : inputs) {
      v.ref().retire(); // unmapped and deleted when the last search releases it
      long gen = previous.segment(v.id()).orElseThrow().deleteGeneration();
      if (gen > 0) {
        Files.deleteIfExists(dir.resolve(DeletedRows.fileName(v.id(), gen)));
      }
    }
  }

  // ----- helpers ----------------------------------------------------------

  /**
   * Returns a snapshot with pending tombstones added (or, with {@code replace}, set to exactly
   * {@code stale}). Changed bit sets are copies; published ones are never changed.
   */
  private Snapshot withPending(
      List<SegmentView> views, List<RecordStore.Location> stale, boolean replace) {
    Map<Long, BitSet> pending = new HashMap<>();
    for (RecordStore.Location l : stale) {
      SegmentView v = view(views, l.segment());
      pending
          .computeIfAbsent(l.segment(), id -> replace ? new BitSet() : (BitSet) v.pending().clone())
          .set(l.row());
    }
    List<SegmentView> out = new ArrayList<>(views.size());
    for (SegmentView v : views) {
      BitSet p = pending.get(v.id());
      if (p != null) {
        out.add(new SegmentView(v.ref(), v.deleted(), p));
      } else if (replace && !v.pending().isEmpty()) {
        out.add(new SegmentView(v.ref(), v.deleted(), new BitSet()));
      } else {
        out.add(v);
      }
    }
    return new Snapshot(memVectors, out);
  }

  private void publish(Snapshot s) {
    Lock w = state.writeLock();
    w.lock();
    try {
      current = s;
    } finally {
      w.unlock();
    }
  }

  private record Candidate(
      float score, @Nullable Hit memHit, @Nullable SegmentView segment, int row) {}

  private static void offer(PriorityQueue<Candidate> heap, int k, Candidate c) {
    if (heap.size() < k) {
      heap.add(c);
    } else if (c.score() > heap.peek().score()) {
      heap.poll();
      heap.add(c);
    }
  }

  private boolean isLive(String id) throws IOException {
    WalOperation pending = undrainedById.get(id);
    if (pending != null) {
      return pending instanceof WalOperation.Upsert;
    }
    if (memSequences.containsKey(id)) {
      return memVectors.get(id).isPresent();
    }
    return store.get(id).isPresent();
  }

  private static SegmentView view(List<SegmentView> views, long segmentId) {
    for (SegmentView v : views) {
      if (v.id() == segmentId) {
        return v;
      }
    }
    throw new IllegalStateException("segment " + segmentId + " is not live");
  }

  private void checkUsable() {
    if (closed) {
      throw new IllegalStateException("collection is closed");
    }
    Exception f = failure;
    if (f != null) {
      throw new IllegalStateException("collection failed; open it again to recover", f);
    }
  }

  private static void checkId(String id) {
    if (id == null || id.isEmpty()) {
      throw new IllegalArgumentException("id must be a non-empty string");
    }
  }

  private void checkVector(float[] v, String what) {
    if (v == null) {
      throw new IllegalArgumentException(what + " is null");
    }
    if (v.length != dim) {
      throw new IllegalArgumentException(
          "expected " + what + " of dim " + dim + ", got " + v.length);
    }
    for (float x : v) {
      if (!Float.isFinite(x)) {
        throw new IllegalArgumentException(what + " contains NaN or infinity");
      }
    }
  }

  /** The committed manifest. For tests. */
  Manifest manifest() {
    writer.lock();
    try {
      return manifest;
    } finally {
      writer.unlock();
    }
  }

  /** Pins the current snapshot, as a running search does. For tests. */
  Pin pinSnapshot() {
    Snapshot snap;
    Lock read = state.readLock();
    read.lock();
    try {
      checkUsable();
      snap = current;
      snap.acquire();
    } finally {
      read.unlock();
    }
    return snap::release;
  }

  private void closeFiles() throws IOException {
    IOException first = null;
    List<Closeable> all = new ArrayList<>();
    if (wal != null) {
      all.add(wal);
    }
    for (SegmentView v : current.segments()) {
      all.add(v.ref()::release); // drops the collection's reference
    }
    all.add(store);
    for (Closeable c : all) {
      try {
        c.close();
      } catch (IOException e) {
        if (first == null) {
          first = e;
        } else {
          first.addSuppressed(e);
        }
      }
    }
    if (first != null) {
      throw first;
    }
  }
}

package dev.vectordb;

import dev.vectordb.storage.CompactionPolicy;
import dev.vectordb.storage.DeletedRows;
import dev.vectordb.storage.FileSync;
import dev.vectordb.storage.KeywordReader;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.RecordStore;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.WalBatch;
import dev.vectordb.storage.WalBatchCodec;
import dev.vectordb.storage.WalOperation;
import dev.vectordb.storage.WalReader;
import dev.vectordb.storage.WalWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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
 * undrained operations first; {@link #size}, {@link #scroll}, a flush, a compaction, and a close
 * drain first. A write drains when the undrained operations reach the memtable limit. When the
 * memtable holds {@link CollectionOptions#memtableLimit} IDs, it flushes to an immutable segment,
 * and the manifest transaction commits the flush. Compaction runs after each flush, when {@link
 * CompactionPolicy} selects segments.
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
 *   <li>One writer at a time: writes, flushes, compactions, {@link #get}, {@link #size}, and {@link
 *       #scroll} hold the writer lock. Only the writer uses the SQLite connection.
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
    /**
     * A merge ran: its segment file is written, nothing is committed, and in {@link
     * Compaction#BACKGROUND} mode the writer lock is not held, so writes can go on here.
     */
    AFTER_MERGE_RUN,
    /** The merged segment file is written and forced; the compaction is not committed. */
    AFTER_COMPACTION_WRITE,
    /** The compaction is committed; the input segment files are not deleted. */
    AFTER_COMPACTION_COMMIT
  }

  /** A pinned snapshot. For tests. */
  interface Pin extends Closeable {}

  static final String DB_FILE = "collection.db";

  /** Read-only connections for parallel keyword searches: one per processor, at most 8. */
  private static final int KEYWORD_READERS =
      Math.min(8, Runtime.getRuntime().availableProcessors());

  private static final String DIM_KEY = "dim";
  private static final String METRIC_KEY = "metric";
  private static final String STORAGE_KEY = "storage";
  private static final String INDEXED_FIELDS_KEY = "indexed_fields";

  /** Durability of the last open; it tells recovery how the newest WAL file was written. */
  private static final String DURABILITY_KEY = "wal_durability";

  private final Path dir;
  private final int dim;
  private final Metric metric;
  private final CollectionOptions options;
  private final RecordStore store;
  private final KeywordReader keywords;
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

  /** Set by close: background merges stop and are not committed. */
  private volatile boolean stopping;

  /** The merge thread, or null with {@link Compaction#INLINE}. */
  private final @Nullable ExecutorService merger;

  /** The last task given to the merge thread. Written under the writer lock. */
  private volatile @Nullable Future<?> backgroundMerge;

  /** Segments that a running merge uses; no other merge selects them. Writer lock held. */
  private final Set<Long> merging = new HashSet<>();

  /** The next unused segment ID, reserved in memory (see {@link #allocateSegmentId}). */
  private long nextSegmentId;

  private volatile @Nullable Exception failure;

  /** A mapped segment, shared by snapshots. Unmapped when the last reference is released. */
  private DurableCollection(
      Path dir,
      int dim,
      Metric metric,
      CollectionOptions options,
      RecordStore store,
      KeywordReader keywords,
      Manifest manifest,
      FaultInjector faults) {
    this.dir = dir;
    this.faults = faults;
    this.dim = dim;
    this.metric = metric;
    this.options = options;
    this.store = store;
    this.keywords = keywords;
    this.manifest = manifest;
    this.nextSegmentId = manifest.nextSegmentId();
    this.merger =
        options.compaction() == Compaction.BACKGROUND
            ? Executors.newSingleThreadExecutor(
                Thread.ofPlatform().daemon().name("vectordb-merge-" + dir.getFileName()).factory())
            : null;
    this.memVectors = newMemtable();
    this.current = new Snapshot(memVectors, List.of());
  }

  /** Opens or creates a collection with the default options. */
  public static DurableCollection open(Path dir, int dim, Metric metric) throws IOException {
    return open(dir, dim, metric, CollectionOptions.defaults());
  }

  /**
   * Opens the collection in {@code dir}, or creates it when the directory has none. Recovers the
   * state of the last acknowledged write.
   *
   * @throws IllegalArgumentException if an existing collection has another dimension or metric
   * @throws IOException if a file cannot be read, or a file is corrupt
   */
  public static DurableCollection open(Path dir, int dim, Metric metric, CollectionOptions options)
      throws IOException {
    return open(dir, dim, metric, options, point -> {});
  }

  /**
   * Opens an existing collection with the dimension, metric, and storage stored in it. The storage
   * of {@code options} is replaced by the stored one; the other options apply as given.
   *
   * @throws NoSuchFileException if {@code dir} has no collection database
   * @throws IOException if the stored settings are missing or not valid, or the collection cannot
   *     be opened
   */
  public static DurableCollection openExisting(Path dir, CollectionOptions options)
      throws IOException {
    Objects.requireNonNull(options, "options");
    Path db = dir.resolve(DB_FILE);
    if (!Files.isRegularFile(db)) {
      throw new NoSuchFileException(db.toString(), null, "not a collection");
    }
    int dim;
    Metric metric;
    VectorStorage storage;
    Set<String> indexedFields;
    try (RecordStore store = RecordStore.open(db)) {
      try {
        dim = Integer.parseInt(requiredSetting(store, dir, DIM_KEY));
        metric = Metric.valueOf(requiredSetting(store, dir, METRIC_KEY));
        storage = VectorStorage.valueOf(store.setting(STORAGE_KEY).orElse("FLOAT32"));
        indexedFields = storedIndexedFields(store);
      } catch (IllegalArgumentException e) {
        throw new IOException(dir + ": stored settings are not valid", e);
      }
    }
    return open(
        dir,
        dim,
        metric,
        options.withStorage(storage, options.oversample()).withIndexedFields(indexedFields));
  }

  /** The indexed fields stored at creation; none for collections created before the setting. */
  private static Set<String> storedIndexedFields(RecordStore store) throws IOException {
    String value = store.setting(INDEXED_FIELDS_KEY).orElse("");
    return value.isEmpty() ? Set.of() : Set.of(value.split("\n"));
  }

  private static String indexedFieldsSetting(Set<String> fields) {
    return String.join("\n", fields);
  }

  private static String requiredSetting(RecordStore store, Path dir, String key)
      throws IOException {
    return store
        .setting(key)
        .orElseThrow(() -> new IOException(dir + ": missing setting '" + key + "'"));
  }

  static DurableCollection open(
      Path dir, int dim, Metric metric, CollectionOptions options, FaultInjector faults)
      throws IOException {
    Objects.requireNonNull(dir, "dir");
    Objects.requireNonNull(metric, "metric");
    Objects.requireNonNull(options, "options");
    if (dim < 1) {
      throw new IllegalArgumentException("dim must be at least 1");
    }
    Files.createDirectories(dir);
    RecordStore store = RecordStore.open(dir.resolve(DB_FILE));
    KeywordReader keywords = null;
    DurableCollection c = null;
    try {
      checkSettings(store, dim, metric, options.storage());
      checkIndexedFields(store, options.indexedFields());
      keywords = KeywordReader.open(dir.resolve(DB_FILE), KEYWORD_READERS);
      c =
          new DurableCollection(
              dir, dim, metric, options, store, keywords, store.readManifest(), faults);
      c.writer.lock();
      try {
        c.recover();
      } finally {
        c.writer.unlock();
      }
      if (options.durability() == Durability.INTERVAL) {
        c.startSyncer();
      }
      c.buildIndexes();
      return c;
    } catch (IOException | RuntimeException e) {
      try {
        if (c != null) {
          c.closeFiles();
        } else {
          if (keywords != null) {
            keywords.close();
          }
          store.close();
        }
      } catch (IOException closeFailure) {
        e.addSuppressed(closeFailure);
      }
      throw e;
    }
  }

  private static void checkSettings(
      RecordStore store, int dim, Metric metric, VectorStorage storage) throws IOException {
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
    String storedStorage = store.setting(STORAGE_KEY).orElse(VectorStorage.FLOAT32.name());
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

  /**
   * Stores the indexed fields of a new collection, or checks them against the stored ones. They are
   * fixed at creation, as Qdrant and Milvus create a field index on purpose.
   */
  private static void checkIndexedFields(RecordStore store, Set<String> fields) throws IOException {
    Optional<String> stored = store.setting(INDEXED_FIELDS_KEY);
    if (stored.isEmpty() && store.count() == 0 && store.readManifest().segments().isEmpty()) {
      store.putSettings(Map.of(INDEXED_FIELDS_KEY, indexedFieldsSetting(fields)));
      return;
    }
    Set<String> existing = storedIndexedFields(store);
    if (!existing.equals(fields)) {
      throw new IllegalArgumentException(
          "collection has indexed fields "
              + new TreeSet<>(existing)
              + ", not "
              + fields
              + ". A change of indexed fields needs a rebuild of the collection.");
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
      return new SegmentView(
          new SegmentRef(s, file, options.indexedFields()), deleted, new BitSet());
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
    return new VectorCollection(dim, metric.onPreparedVectors());
  }

  // ----- public API -------------------------------------------------------

  /** The number of dimensions of every vector. */
  public int dim() {
    return dim;
  }

  /** The similarity metric. */
  public Metric metric() {
    return metric;
  }

  /** The options this collection was opened with. */
  public CollectionOptions options() {
    return options;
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
      ops.add(new WalOperation.Upsert(r.id(), metric.prepare(r.vector()), r.metadata(), r.text()));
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
      return store.get(id).map(this::fullRecord);
    } finally {
      writer.unlock();
    }
  }

  /**
   * Returns one page of the live records in ID order, as the scroll APIs of Qdrant and Weaviate do
   * (ADR-0009). Pass the {@link RecordPage#next} ID of a page as {@code after} to read the next
   * page. IDs compare as UTF-8 bytes. Each page reads the newest committed state: a record written
   * between two pages is in a later page when its ID comes after {@code after}, and a deleted
   * record is in no later page. For cosine collections the vectors are unit length.
   *
   * @param after the last ID of the previous page, or null for the first page
   * @param limit the largest number of records in the page
   * @param filter metadata filter, or null for all records
   * @throws IllegalArgumentException if {@code limit} is not positive
   */
  public RecordPage scroll(
      @Nullable String after, int limit, @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    if (limit <= 0) {
      throw new IllegalArgumentException("limit must be positive: " + limit);
    }
    writer.lock();
    try {
      checkUsable();
      drain();
      return RecordScan.page(store, after, limit, filter, this::fullRecord);
    } finally {
      writer.unlock();
    }
  }

  /**
   * The record with its vector, from the memtable or a segment. The caller holds the writer lock,
   * which keeps the segment mapped: only a writer retires a segment.
   */
  private VectorRecord fullRecord(RecordStore.StoredRecord stored) {
    RecordStore.Location loc = stored.location();
    if (loc == null) {
      return memVectors
          .get(stored.id())
          .orElseThrow(
              () -> new IllegalStateException("record not in the memtable: " + stored.id()));
    }
    float[] v = view(current.segments(), loc.segment()).segment().vector(loc.row());
    return new VectorRecord(stored.id(), v, stored.metadata(), stored.text());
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
      FusionOptions fusion)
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

  /**
   * {@link #searchHybrid} with {@link FusionOptions#DEFAULT}, and at least {@code k} candidates.
   */
  public List<Hit> searchHybrid(
      float[] vector, String text, int k, @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    FusionOptions f = FusionOptions.DEFAULT;
    return searchHybrid(vector, text, k, filter, f.withCandidateK(Math.max(k, f.candidateK())));
  }

  /**
   * Keyword search (BM25, ADR-0006) over the text of live records that pass {@code filter} (or all
   * when it is null). Scores are FTS5 {@code bm25()} negated, so higher is better; results are
   * sorted best first. Each term of {@code query} is matched literally, and a record matches when
   * it contains any term. Records without text never match. Like vector search, it sees a write
   * with {@link Durability#INTERVAL} after the next drain.
   *
   * <p>It runs on a pool of read-only SQLite connections, in parallel with other searches and with
   * writes; it does not take the writer lock (ADR-0006).
   */
  public List<Hit> searchKeyword(
      String query, int k, @Nullable Predicate<Map<String, Object>> filter) throws IOException {
    Objects.requireNonNull(query, "query");
    if (k < 1) {
      throw new IllegalArgumentException("k must be at least 1");
    }
    checkUsable();
    List<KeywordReader.KeywordHit> found =
        keywords.keyword(
            query,
            k,
            filter == null ? meta -> true : meta -> filter.test(MetadataCodec.decode(meta)));
    List<Hit> hits = new ArrayList<>(found.size());
    for (KeywordReader.KeywordHit h : found) {
      hits.add(new Hit(h.id(), (float) h.score(), MetadataCodec.decode(h.metadata())));
    }
    return hits;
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
    float[] q = metric.prepare(query);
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
      return new SegmentSearch(options, metric, q, qq, k, filter).search(snap, memHits);
    } finally {
      snap.release();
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
    awaitMerges(); // the merge thread needs the writer lock to finish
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
      stopMerger();
    } finally {
      closeUnderWriterLock();
    }
  }

  /** Cancels a running background merge and waits for the merge thread to end. */
  private void stopMerger() throws IOException {
    stopping = true;
    if (merger == null) {
      return;
    }
    merger.shutdown();
    try {
      if (!merger.awaitTermination(1, TimeUnit.MINUTES)) {
        throw new IOException("the merge thread did not stop");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("interrupted while stopping the merge thread");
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
      // No caller waits for a background drain, so the next call on the collection reports it.
      // drain() normally stores it first; this keeps that true for any other path.
      if (failure == null) {
        failure = e;
      }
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
    List<String> ids = new ArrayList<>();
    List<Long> seqs = new ArrayList<>();
    for (Map.Entry<String, Long> e : memSequences.entrySet()) {
      if (memVectors.get(e.getKey()).isPresent()) {
        ids.add(e.getKey());
        seqs.add(e.getValue());
      }
    }
    int rows = ids.size();
    // A flush of deletes only writes no segment and needs no ID.
    long segmentId = rows > 0 ? allocateSegmentId() : 0;
    NewSegment segment = new NewSegment(segmentId, dim, rows);
    for (int r = 0; r < rows; r++) {
      VectorRecord rec = memVectors.get(ids.get(r)).orElseThrow();
      segment.add(rec.id(), seqs.get(r), rec.vector(), MetadataCodec.encode(rec.metadata()));
    }
    List<Manifest.SegmentEntry> added = new ArrayList<>();
    if (rows > 0) {
      added.add(segment.writeWithoutIndex(dir, options)); // the merge thread adds the index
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
            new Manifest.Commit(
                added, List.of(), generations, segment.locations(), nextSequence - 1));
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
    scheduleMerges();
  }

  /**
   * After a flush: runs the due merges now ({@link Compaction#INLINE}), or starts the merge thread
   * when it is not running ({@link Compaction#BACKGROUND}). Writer lock held.
   */
  private void scheduleMerges() throws IOException {
    if (merger == null) {
      compactWhileDue();
      return;
    }
    Future<?> running = backgroundMerge;
    if (running == null || running.isDone()) {
      backgroundMerge = merger.submit(this::mergeInBackground);
    }
  }

  /** Runs the due merges in this thread, holding the writer lock. */
  private int compactWhileDue() throws IOException {
    int runs = 0;
    for (Merge m = planMerge(); m != null; m = planMerge()) {
      try {
        Merge.Output out = m.run(dir, dim, options, metric, () -> false);
        faults.at(CrashPoint.AFTER_MERGE_RUN);
        commitMerge(m, out);
      } finally {
        finishMerge(m);
      }
      runs++;
    }
    return runs;
  }

  /**
   * The merge thread: plans and commits each merge under the writer lock, and runs it without the
   * lock. An error makes the collection unusable, as a failed drain does; close cancels it.
   */
  private void mergeInBackground() {
    while (true) {
      Merge m;
      writer.lock();
      try {
        if (stopping || failure != null) {
          return;
        }
        m = planMerge();
      } finally {
        writer.unlock();
      }
      if (m == null) {
        return;
      }
      boolean committed = false;
      try {
        Merge.Output out = m.run(dir, dim, options, metric, () -> stopping);
        faults.at(CrashPoint.AFTER_MERGE_RUN);
        writer.lock();
        try {
          if (!stopping && failure == null) {
            commitMerge(m, out);
            committed = true;
          }
        } finally {
          writer.unlock();
        }
      } catch (CancellationException e) {
        // close() cancelled the merge; Merge.run deleted its file
      } catch (IOException | RuntimeException e) {
        recordFailure(e);
      } catch (Error e) {
        recordFailure(new IOException("background compaction failed", e));
        throw e;
      } finally {
        endMerge(m, committed);
      }
      if (!committed) {
        return;
      }
      try {
        buildIndexes(); // outside the writer lock, so that writes go on
      } catch (IOException | RuntimeException e) {
        recordFailure(e);
        return;
      }
    }
  }

  /**
   * Builds the metadata index of each segment that has none yet (ADR-0004 decision 7), so that the
   * first filtered search does not wait for it. Takes no writer lock: it holds a snapshot.
   */
  private void buildIndexes() throws IOException {
    if (options.indexedFields().isEmpty()) {
      return;
    }
    Snapshot snap;
    Lock read = state.readLock();
    read.lock();
    try {
      snap = current;
      snap.acquire();
    } finally {
      read.unlock();
    }
    try {
      for (SegmentView v : snap.segments()) {
        v.ref().index();
      }
    } finally {
      snap.release();
    }
  }

  private void recordFailure(Exception e) {
    writer.lock();
    try {
      if (failure == null) {
        failure = e;
      }
    } finally {
      writer.unlock();
    }
  }

  /** Ends a merge of the merge thread; deletes the file of a merge that did not commit. */
  private void endMerge(Merge m, boolean committed) {
    writer.lock();
    try {
      finishMerge(m);
      if (!committed) {
        Files.deleteIfExists(dir.resolve(Segment.fileName(m.segmentId())));
      }
    } catch (IOException e) {
      if (failure == null) {
        failure = e;
      }
    } finally {
      writer.unlock();
    }
  }

  /** Plans the next due merge of segments that no other merge uses, or null. Writer lock held. */
  private @Nullable Merge planMerge() {
    List<Manifest.SegmentEntry> free = new ArrayList<>();
    for (Manifest.SegmentEntry e : manifest.segments()) {
      if (!merging.contains(e.id())) {
        free.add(e);
      }
    }
    List<Long> selected =
        CompactionPolicy.select(free, options.memtableLimit(), options.segmentsPerTier());
    if (selected.isEmpty()) {
      selected = unindexed(free);
    }
    if (selected.isEmpty()) {
      return null;
    }
    List<SegmentView> inputs = new ArrayList<>(selected.size());
    for (long id : selected) {
      inputs.add(view(current.segments(), id));
    }
    merging.addAll(selected);
    return new Merge(allocateSegmentId(), inputs);
  }

  /**
   * The oldest segment that lacks the index or the PQ codes of the collection although it has
   * enough live rows for them, or none. A flush writes neither, so the merge thread rewrites such a
   * segment, as Qdrant's optimizer indexes a plain segment (ADR-0004 decision 2).
   */
  private List<Long> unindexed(List<Manifest.SegmentEntry> free) {
    for (Manifest.SegmentEntry e : free) {
      long live = (long) e.rows() - e.deletedRows();
      Segment segment = view(current.segments(), e.id()).segment();
      if (lacksIndex(live, segment) || lacksPqCodes(live, segment)) {
        return List.of(e.id());
      }
    }
    return List.of();
  }

  /**
   * True when a segment of {@code live} rows should have the index of the collection but has not.
   */
  private boolean lacksIndex(long live, Segment segment) {
    IndexKind kind = options.index();
    return live >= kind.minRows(options) && !kind.builtIn(segment);
  }

  /**
   * True when a segment of {@code live} rows should have the PQ codes that the collection stores
   * but has not (ADR-0005 decision 8).
   */
  private boolean lacksPqCodes(long live, Segment segment) {
    return options.storage().pqCodes() && live >= options.pq().minRows() && !segment.hasPqCodes();
  }

  /**
   * Commits a merge that ran: carries the deletes made since it started into the new segment,
   * commits the manifest, publishes the new segment list, and retires the inputs. Rows with a
   * pending tombstone were copied; their records-table location moved with them, so the pending
   * tombstones are rebuilt on the new rows. Writer lock held.
   */
  private void commitMerge(Merge m, Merge.Output out) throws IOException {
    List<Long> selected = m.inputIds();
    List<SegmentView> inputs = new ArrayList<>(selected.size());
    for (long id : selected) {
      inputs.add(view(current.segments(), id));
    }
    Manifest.SegmentEntry entry = out.entry();
    List<Manifest.SegmentEntry> added = new ArrayList<>();
    if (entry != null) {
      int[] carried = m.carriedDeletes(out, inputs);
      if (carried.length > 0) {
        DeletedRows d = DeletedRows.none(entry.rows()).with(carried);
        d.write(dir, entry.id(), 1);
        entry = new Manifest.SegmentEntry(entry.id(), entry.rows(), 1, d.count());
      }
      added.add(entry);
    }
    faults.at(CrashPoint.AFTER_COMPACTION_WRITE);
    FileSync.forceDirectory(dir);

    Manifest previous = manifest;
    manifest =
        store.commit(new Manifest.Commit(added, selected, List.of(), List.of(), out.moves(), 0));
    faults.at(CrashPoint.AFTER_COMPACTION_COMMIT);

    // Committed. Publish the new segment list, then retire the inputs.
    SegmentView fresh =
        entry == null ? null : openSegment(manifest.segment(entry.id()).orElseThrow());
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

  /** Frees the inputs of a merge for later merges and drops its references. Writer lock held. */
  private void finishMerge(Merge m) throws IOException {
    merging.removeAll(m.inputIds());
    m.release();
  }

  /**
   * A new segment ID. IDs are reserved in memory, so a background merge and a flush can each hold
   * one; an ID that never commits leaves only a file that recovery deletes. Writer lock held.
   */
  private long allocateSegmentId() {
    return nextSegmentId++;
  }

  /** Waits until the merge thread has no running merge. Call without the writer lock. */
  void awaitMerges() throws IOException {
    Future<?> running = backgroundMerge;
    if (running == null) {
      return;
    }
    try {
      running.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("interrupted while waiting for a compaction");
    } catch (ExecutionException e) {
      throw new IOException("background compaction failed", e.getCause());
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

  /** The records-table row of {@code id}. For tests. */
  Optional<RecordStore.StoredRecord> storedRecord(String id) throws IOException {
    writer.lock();
    try {
      return store.get(id);
    } finally {
      writer.unlock();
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
    all.add(keywords); // waits for running keyword searches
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

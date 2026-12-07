package dev.vectordb;

import dev.vectordb.storage.CompactionPolicy;
import dev.vectordb.storage.DeletedRows;
import dev.vectordb.storage.FileSync;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.RecordStore;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentWriter;
import dev.vectordb.storage.WalBatchCodec;
import dev.vectordb.storage.WalOperation;
import dev.vectordb.storage.WalReader;
import dev.vectordb.storage.WalWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * <p>Write path: a batch is encoded, appended to the write-ahead log (WAL), and forced to disk (one
 * {@code force} per batch). Only then is it written to the records table and the memtable, and
 * acknowledged. When the memtable holds {@link Options#memtableLimit} IDs, it flushes to an
 * immutable segment, and the manifest transaction commits the flush. Compaction runs after each
 * flush, when {@link CompactionPolicy} selects segments.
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
   */
  public record Options(int memtableLimit, int segmentsPerTier) {
    public Options {
      if (memtableLimit < 1) {
        throw new IllegalArgumentException("memtableLimit must be at least 1");
      }
      if (segmentsPerTier < 2) {
        throw new IllegalArgumentException("segmentsPerTier must be at least 2");
      }
    }

    /** Options with the given memtable limit and 8 segments per tier. */
    public Options(int memtableLimit) {
      this(memtableLimit, 8);
    }

    /** The defaults: a memtable of 10,000 IDs and 8 segments per tier (Lucene's default). */
    public static Options defaults() {
      return new Options(10_000, 8);
    }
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

  static final String DB_FILE = "collection.db";
  private static final String DIM_KEY = "dim";
  private static final String METRIC_KEY = "metric";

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
      checkSettings(store, dim, metric);
      c = new DurableCollection(dir, dim, metric, options, store, store.readManifest(), faults);
      c.writer.lock();
      try {
        c.recover();
      } finally {
        c.writer.unlock();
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

  private static void checkSettings(RecordStore store, int dim, Metric metric) throws IOException {
    Optional<String> storedDim = store.setting(DIM_KEY);
    if (storedDim.isEmpty()) {
      store.putSettings(Map.of(DIM_KEY, Integer.toString(dim), METRIC_KEY, metric.name()));
      return;
    }
    String storedMetric = store.setting(METRIC_KEY).orElse("");
    if (!storedDim.get().equals(Integer.toString(dim)) || !storedMetric.equals(metric.name())) {
      throw new IllegalArgumentException(
          "collection has dim "
              + storedDim.get()
              + " and metric "
              + storedMetric
              + ", not "
              + dim
              + " and "
              + metric);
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
    for (Path file : WalReader.listFiles(dir)) {
      WalReader.Result r =
          WalReader.replay(
              file,
              previous,
              true,
              (first, count, payload) -> {
                if (first > flushed) {
                  applyDurable(first, WalBatchCodec.decode(payload, count), false);
                }
              });
      previous = r.lastSequence();
      last = Math.max(last, r.lastSequence());
      if (r.lastSequence() <= flushed) {
        Files.delete(file); // every operation in it is in a segment
      } else {
        walFiles.add(file);
      }
    }
    nextSequence = last + 1;
    publish(withPending(current.segments(), store.staleRows(), true));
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
      return store.count();
    } finally {
      writer.unlock();
    }
  }

  /**
   * Inserts or replaces records. The batch is validated first; if a record is invalid, nothing is
   * written. When this method returns, the batch is durable.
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
      ops.add(new WalOperation.Upsert(r.id(), v, r.metadata(), null));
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
   * Deletes records by ID. Unknown IDs are ignored. When this method returns, the delete is
   * durable.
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
      return Optional.of(new VectorRecord(id, v, stored.get().metadata()));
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

  private List<Hit> searchSegments(
      Snapshot snap,
      List<Hit> memHits,
      float[] q,
      float qq,
      int k,
      @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    PriorityQueue<Candidate> heap =
        new PriorityQueue<>(Comparator.comparingDouble(Candidate::score));
    for (Hit h : memHits) {
      offer(heap, k, new Candidate(h.score(), h, null, 0));
    }
    float[] block = new float[VectorCollection.BLOCK_ROWS];
    for (SegmentView v : snap.segments()) {
      Segment seg = v.ref.segment;
      int rows = seg.rows();
      for (int start = 0; start < rows; start += block.length) {
        int n = Math.min(block.length, rows - start);
        seg.scoreRows(q, qq, metric == Metric.L2, start, n, block);
        for (int i = 0; i < n; i++) {
          int row = start + i;
          float s = block[i];
          if (!v.isLive(row) || (heap.size() == k && s <= heap.peek().score())) {
            continue;
          }
          if (filter != null && !filter.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
            continue;
          }
          offer(heap, k, new Candidate(s, null, v, row));
        }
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
    writer.lock();
    try {
      if (closed) {
        return;
      }
      Lock w = state.writeLock();
      w.lock();
      try {
        closed = true; // no search acquires a snapshot after this
      } finally {
        w.unlock();
      }
      closeFiles();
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
    long first = nextSequence;
    try {
      WalWriter w = Objects.requireNonNull(wal, "wal");
      w.append(first, ops.size(), payload);
      w.sync(); // durable from here; recovery replays it
      faults.at(CrashPoint.AFTER_WAL_SYNC);
      nextSequence += ops.size();
      applyDurable(first, ops, true);
      if (memSequences.size() >= options.memtableLimit()) {
        flushMemtable();
      }
    } catch (IOException | RuntimeException e) {
      failure = e;
      throw e;
    }
  }

  /**
   * Applies a durable batch to the records table and the memtable.
   *
   * @param markStale look up and publish the new pending tombstones now (false during WAL replay,
   *     which loads them all at the end)
   */
  private void applyDurable(long first, List<WalOperation> ops, boolean markStale)
      throws IOException {
    store.apply(first, ops);
    List<RecordStore.Location> stale = new ArrayList<>();
    if (markStale) {
      for (WalOperation op : ops) {
        String id =
            switch (op) {
              case WalOperation.Upsert u -> u.id();
              case WalOperation.Delete d -> d.id();
            };
        store.staleRow(id).ifPresent(stale::add);
      }
    }
    Lock w = state.writeLock();
    w.lock();
    try {
      long seq = first;
      for (WalOperation op : ops) {
        switch (op) {
          case WalOperation.Upsert u -> {
            memVectors.upsert(List.of(new VectorRecord(u.id(), u.vector(), u.metadata())));
            memSequences.put(u.id(), seq);
          }
          case WalOperation.Delete d -> {
            memVectors.delete(List.of(d.id()));
            memSequences.put(d.id(), seq);
          }
        }
        seq++;
      }
      if (!stale.isEmpty()) {
        current = withPending(current.segments(), stale, false);
      }
    } finally {
      w.unlock();
    }
  }

  private void flushMemtable() throws IOException {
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
          meta);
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
          dir.resolve(Segment.fileName(segmentId)), segmentId, dim, rows, vectors, ids, seqs, meta);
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

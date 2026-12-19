package dev.vectordb;

import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Tuning options of a {@link DurableCollection}. Immutable and thread-safe.
 *
 * @param memtableLimit number of IDs in the memtable that starts a flush; also the floor size of
 *     the compaction tiers
 * @param segmentsPerTier segments of one size tier that start a compaction, and segments per merge
 *     ({@link CompactionPolicy})
 * @param storage vector storage of the segments; fixed when the collection is created
 * @param oversample with {@link VectorStorage#INT8} or {@link VectorStorage#PQ}: the scan of the
 *     codes keeps {@code k * oversample} candidates, which are then reranked with float32. 0 turns
 *     rerank off (code scores only).
 * @param durability when a write is forced to disk
 * @param syncInterval with {@link Durability#INTERVAL}: the time between two background drains
 * @param hnsw the HNSW settings (ADR-0004)
 * @param index the approximate index that the merge thread builds for large segments; {@link
 *     IndexKind#HNSW} by default
 * @param ivf the IVF settings, used with {@link IndexKind#IVF} and to search segments with lists
 * @param pq the product-quantization settings, used with {@link VectorStorage#PQ}
 * @param compaction where compactions run; {@link Compaction#BACKGROUND} by default
 * @param indexedFields metadata fields with an index for filters (ADR-0004 decision 7); fixed when
 *     the collection is created. Empty by default.
 */
public record CollectionOptions(
    int memtableLimit,
    int segmentsPerTier,
    VectorStorage storage,
    int oversample,
    Durability durability,
    Duration syncInterval,
    HnswOptions hnsw,
    IndexKind index,
    IvfOptions ivf,
    PqOptions pq,
    Compaction compaction,
    Set<String> indexedFields) {
  /** Default rerank oversample factor (ADR-0005; set by the Phase 1 measurement). */
  public static final int DEFAULT_OVERSAMPLE = 4;

  /** Default sync interval of {@link Durability#INTERVAL} (ADR-0001). */
  public static final Duration DEFAULT_SYNC_INTERVAL = Duration.ofMillis(200);

  /** The shortest sync interval allowed. */
  public static final Duration MIN_SYNC_INTERVAL = Duration.ofMillis(1);

  public CollectionOptions {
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
    Objects.requireNonNull(index, "index");
    Objects.requireNonNull(ivf, "ivf");
    Objects.requireNonNull(pq, "pq");
    Objects.requireNonNull(compaction, "compaction");
    indexedFields = Collections.unmodifiableSet(new TreeSet<>(indexedFields));
    for (String field : indexedFields) {
      if (field.isEmpty() || field.indexOf('\n') >= 0) {
        throw new IllegalArgumentException("an indexed field name must be one non-empty line");
      }
    }
  }

  /** Float32, per-request options with the given memtable limit and segments per tier. */
  public CollectionOptions(int memtableLimit, int segmentsPerTier) {
    this(
        memtableLimit,
        segmentsPerTier,
        VectorStorage.FLOAT32,
        DEFAULT_OVERSAMPLE,
        Durability.REQUEST,
        DEFAULT_SYNC_INTERVAL,
        HnswOptions.DEFAULT,
        IndexKind.HNSW,
        IvfOptions.DEFAULT,
        PqOptions.DEFAULT,
        Compaction.BACKGROUND,
        Set.of());
  }

  /** Float32 options with the given memtable limit and 8 segments per tier. */
  public CollectionOptions(int memtableLimit) {
    this(memtableLimit, 8);
  }

  /**
   * The defaults: float32, a memtable of 10,000 IDs, 8 segments per tier (Lucene's default),
   * durability per request, HNSW graphs for segments of 5,000 rows or more, and compactions in the
   * background.
   */
  public static CollectionOptions defaults() {
    return new CollectionOptions(10_000, 8);
  }

  /** These options with another storage and oversample factor. */
  public CollectionOptions withStorage(VectorStorage newStorage, int newOversample) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        newStorage,
        newOversample,
        durability,
        syncInterval,
        hnsw,
        index,
        ivf,
        pq,
        compaction,
        indexedFields);
  }

  /** These options with another durability and sync interval. */
  public CollectionOptions withDurability(Durability newDurability, Duration newSyncInterval) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        newDurability,
        newSyncInterval,
        hnsw,
        index,
        ivf,
        pq,
        compaction,
        indexedFields);
  }

  /** These options with other HNSW settings. */
  public CollectionOptions withHnsw(HnswOptions newHnsw) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        newHnsw,
        index,
        ivf,
        pq,
        compaction,
        indexedFields);
  }

  /** These options with another approximate index for large segments. */
  public CollectionOptions withIndex(IndexKind newIndex) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        hnsw,
        newIndex,
        ivf,
        pq,
        compaction,
        indexedFields);
  }

  /** These options with other IVF settings. */
  public CollectionOptions withIvf(IvfOptions newIvf) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        hnsw,
        index,
        newIvf,
        pq,
        compaction,
        indexedFields);
  }

  /** These options with other product-quantization settings. */
  public CollectionOptions withPq(PqOptions newPq) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        hnsw,
        index,
        ivf,
        newPq,
        compaction,
        indexedFields);
  }

  /** These options with another compaction mode. */
  public CollectionOptions withCompaction(Compaction newCompaction) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        hnsw,
        index,
        ivf,
        pq,
        newCompaction,
        indexedFields);
  }

  /** These options with another set of indexed metadata fields. */
  public CollectionOptions withIndexedFields(Set<String> fields) {
    return new CollectionOptions(
        memtableLimit,
        segmentsPerTier,
        storage,
        oversample,
        durability,
        syncInterval,
        hnsw,
        index,
        ivf,
        pq,
        compaction,
        fields);
  }
}

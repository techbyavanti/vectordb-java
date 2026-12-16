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
 * @param oversample with {@link VectorStorage#INT8}: the int8 scan keeps {@code k * oversample}
 *     candidates, which are then reranked with float32. 0 turns rerank off (int8 scores only).
 * @param durability when a write is forced to disk
 * @param syncInterval with {@link Durability#INTERVAL}: the time between two background drains
 * @param hnsw the approximate index of large segments (ADR-0004)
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
        compaction,
        fields);
  }
}

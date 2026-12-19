package dev.vectordb;

/**
 * Vector storage of the segments (ADR-0005). The memtable always holds float32, and every segment
 * keeps its float32 vectors for the rerank. Each constant states which codes a segment gets, so a
 * new kind of codes is a new constant.
 *
 * <p>Immutable and thread-safe.
 */
public enum VectorStorage {
  /** Float32 vectors only; search scans them. */
  FLOAT32(false, false),

  /**
   * Int8 codes, written by every flush and merge; search scans the codes, then reranks with
   * float32.
   */
  INT8(true, false),

  /**
   * Product-quantization codes ({@link PqOptions}), written by the merge thread, not by a flush, so
   * the training does not delay writes; the merge thread also rewrites each flushed segment of at
   * least the {@code minRows} of the index. Search scans the codes, then reranks with float32;
   * segments without codes are scanned with float32. Core library only (ADR-0005 decision 8).
   */
  PQ(false, true);

  private final boolean int8;
  private final boolean pq;

  VectorStorage(boolean int8, boolean pq) {
    this.int8 = int8;
    this.pq = pq;
  }

  /** True when searches scan codes and rerank with float32. */
  boolean scansCodes() {
    return int8 || pq;
  }

  /** True when flushes and merges write int8 codes. */
  boolean int8Codes() {
    return int8;
  }

  /** True when the merge thread writes PQ codes. */
  boolean pqCodes() {
    return pq;
  }
}

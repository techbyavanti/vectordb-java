package dev.vectordb;

/**
 * Product-quantization settings of a {@link DurableCollection} with {@link VectorStorage#PQ}
 * (ADR-0005 decision 8). Immutable and thread-safe.
 *
 * @param subvectorDims dimensions per sub-vector, at least 1; each sub-vector has one code byte, so
 *     the codes take {@code ceil(dim / subvectorDims)} bytes per row
 * @param minRows smallest flushed segment that the merge thread rewrites with codes, at least 1;
 *     every merged segment gets codes
 */
public record PqOptions(int subvectorDims, int minRows) {

  /**
   * 4 dimensions per sub-vector (32 bytes per row at 128 dimensions; float32: 512), codes from
   * 5,000 rows (as the indexes).
   */
  public static final PqOptions DEFAULT = new PqOptions(4, 5_000);

  public PqOptions {
    if (subvectorDims < 1 || minRows < 1) {
      throw new IllegalArgumentException("subvectorDims >= 1 and minRows >= 1 required");
    }
  }

  /** These settings with another sub-vector size. */
  public PqOptions withSubvectorDims(int newSubvectorDims) {
    return new PqOptions(newSubvectorDims, minRows);
  }
}

package dev.vectordb.storage;

/**
 * Scores rows of one segment from their compressed codes, for one query (ADR-0005): int8 codes or
 * product-quantization codes. Higher is more similar, as {@link Segment#scoreRows}: the dot
 * product, or for L2 the negative squared distance, of the decoded vectors. A scan reads fewer
 * bytes than the float32 vectors; the caller reranks the best rows with float32.
 *
 * <p>Not thread-safe: make one for each query and segment ({@link Segment#codeScan}).
 */
public interface CodeScan {

  /**
   * Scores {@code count} rows from {@code startRow}.
   *
   * @param out receives one score per row; at least {@code count} long
   */
  void scoreRows(int startRow, int count, float[] out);
}

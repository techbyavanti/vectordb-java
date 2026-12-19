package dev.vectordb;

/**
 * IVF settings of a {@link DurableCollection} (ADR-0004 decision 9). Immutable and thread-safe. A
 * segment written with at least {@code minRows} rows, when the collection uses {@link
 * IndexKind#IVF}, gets about {@code sqrt(rows)} lists ({@link #lists}). A search reads the {@code
 * nprobe} lists whose centroids are nearest to the query in each such segment.
 *
 * @param nprobe lists read per segment and query, at least 1; a value of at least the number of
 *     lists reads every list, so the search is exact
 * @param minRows smallest segment that gets lists, at least 1
 */
public record IvfOptions(int nprobe, int minRows) {

  /**
   * 32 lists per segment and query, lists from 5,000 rows (as {@link HnswOptions#DEFAULT}). With
   * 32, recall@10 was 0.988 on SIFT-1M, 0.938 on GloVe-100, and 0.995 on FiQA-768, near the recall
   * of the HNSW default (`benchmarks/reports/ivf-hnsw.md`, ADR-0004).
   */
  public static final IvfOptions DEFAULT = new IvfOptions(32, 5_000);

  public IvfOptions {
    if (nprobe < 1 || minRows < 1) {
      throw new IllegalArgumentException("nprobe >= 1 and minRows >= 1 required");
    }
  }

  /**
   * The number of lists of a segment of {@code rows} rows: the square root, rounded, at least 1.
   * The pgvector guide gives {@code sqrt(rows)} above 1,000,000 rows; LanceDB and Milvus give lists
   * of a few thousand rows at most (ADR-0004).
   *
   * @throws IllegalArgumentException if {@code rows} is negative
   */
  public static int lists(int rows) {
    if (rows < 0) {
      throw new IllegalArgumentException("rows must be at least 0: " + rows);
    }
    return Math.max(1, (int) Math.round(Math.sqrt(rows)));
  }

  /** These settings with another number of lists read per query. */
  public IvfOptions withNprobe(int newNprobe) {
    return new IvfOptions(newNprobe, minRows);
  }

  /** These settings with another smallest indexed segment. */
  public IvfOptions withMinRows(int newMinRows) {
    return new IvfOptions(nprobe, newMinRows);
  }
}

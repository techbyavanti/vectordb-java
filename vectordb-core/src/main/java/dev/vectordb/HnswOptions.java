package dev.vectordb;

import dev.vectordb.index.HnswBuilder;
import java.util.Objects;

/**
 * HNSW settings of a {@link DurableCollection} (ADR-0004). Immutable and thread-safe. A segment
 * written with at least {@code minRows} rows gets a graph. Search uses the graph of a segment with
 * at least {@code minRows} rows when the query has no filter; so {@link #OFF} also makes search
 * exact on a collection that has graphs.
 *
 * @param m maximum neighbors per node on upper levels ({@code 2 * m} on level 0), at least 2
 * @param efConstruction build beam, at least 1
 * @param efSearch search beam on level 0, raised to {@code k} when smaller; at least 1
 * @param minRows smallest segment that gets a graph; {@link Integer#MAX_VALUE} turns graphs off
 * @param filterStrategy how a filtered query searches a graph segment; {@link FilterStrategy#AUTO}
 *     chooses per segment
 */
public record HnswOptions(
    int m, int efConstruction, int efSearch, int minRows, FilterStrategy filterStrategy) {
  /**
   * M = 16, efConstruction = 100 (Lucene), efSearch = 100, graphs from 5,000 rows, AUTO. With
   * 5,000, every flushed segment (10,000 IDs) gets a graph from the merge thread; measured in
   * {@code benchmarks/reports/hnsw-min-rows.md} (ADR-0004).
   */
  public static final HnswOptions DEFAULT =
      new HnswOptions(
          HnswBuilder.DEFAULT_M,
          HnswBuilder.DEFAULT_EF_CONSTRUCTION,
          100,
          5_000,
          FilterStrategy.AUTO);

  /** No graphs: every search is exact. */
  public static final HnswOptions OFF = DEFAULT.withMinRows(Integer.MAX_VALUE);

  public HnswOptions {
    if (m < 2 || efConstruction < 1 || efSearch < 1 || minRows < 1) {
      throw new IllegalArgumentException(
          "m >= 2, efConstruction >= 1, efSearch >= 1, and minRows >= 1 required");
    }
    Objects.requireNonNull(filterStrategy, "filterStrategy");
  }

  /** These settings with another search beam. */
  public HnswOptions withEfSearch(int newEfSearch) {
    return new HnswOptions(m, efConstruction, newEfSearch, minRows, filterStrategy);
  }

  /** These settings with another smallest graph segment. */
  public HnswOptions withMinRows(int newMinRows) {
    return new HnswOptions(m, efConstruction, efSearch, newMinRows, filterStrategy);
  }

  /** These settings with another filter strategy. */
  public HnswOptions withFilterStrategy(FilterStrategy newStrategy) {
    return new HnswOptions(m, efConstruction, efSearch, minRows, newStrategy);
  }
}

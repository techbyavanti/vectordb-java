package dev.vectordb;

import dev.vectordb.index.HnswGraph;
import dev.vectordb.index.HnswSearcher;
import dev.vectordb.index.QueryScorer;
import dev.vectordb.storage.MetadataCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * One filtered query on one graph segment, as a {@link GraphFilter} sees it.
 *
 * @param scorer scores a row against the query, with float32 vectors
 * @param ef the search beam ({@code efSearch})
 * @param selectivity the fraction of sampled live rows that pass {@code filter}
 */
record FilteredGraphQuery(
    SegmentView view,
    HnswGraph graph,
    QueryScorer scorer,
    int k,
    int ef,
    Predicate<Map<String, Object>> filter,
    double selectivity) {

  int rows() {
    return view.segment().rows();
  }

  /** Rows expected to pass the filter, rounded up. */
  long expectedMatches() {
    return (long) Math.ceil(selectivity * rows());
  }

  /** True when {@code row} is live and passes the filter. */
  boolean accepts(int row) {
    return view.isLive(row) && matches(row);
  }

  /**
   * True when the metadata of {@code row} passes the filter.
   *
   * @throws UncheckedIOException if the metadata cannot be read (graph callbacks cannot throw
   *     checked exceptions)
   */
  boolean matches(int row) {
    try {
      return filter.test(MetadataCodec.decode(view.segment().metadataBytes(row)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Adds the first {@code k} rows of {@code r} that pass the filter (when {@code filtered}) to
   * {@code out}, but only when there are {@code k} of them.
   *
   * @return the number of rows that passed
   */
  int addHits(HnswSearcher.Result r, boolean filtered, List<Candidate> out) {
    List<Candidate> hits = new ArrayList<>(k);
    for (int i = 0; i < r.size() && hits.size() < k; i++) {
      int row = r.nodes()[i];
      if (!filtered || matches(row)) {
        hits.add(Candidate.ofRow(r.scores()[i], view, row));
      }
    }
    if (!filtered || hits.size() >= k) {
      out.addAll(hits);
    }
    return hits.size();
  }
}

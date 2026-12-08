package dev.vectordb;

import dev.vectordb.index.HnswSearcher;
import java.util.List;

/**
 * {@link FilterStrategy#IN_GRAPH}: traverses the graph through all live rows and collects only
 * matching ones. Falls back to an exact scan when it reaches its visit limit (as Lucene does), or
 * finds fewer matches than expected.
 */
final class InGraphFilter implements GraphFilter {

  /**
   * The search stops after scoring {@code rows / 4} rows. One visit costs a random vector read and
   * a metadata decode, several times one row of a sequential scan.
   */
  static final int VISIT_DIVISOR = 4;

  @Override
  public boolean search(FilteredGraphQuery query, List<Candidate> out) {
    HnswSearcher.Result r =
        HnswSearcher.search(
            query.graph(),
            query.scorer(),
            query::accepts,
            query.k(),
            query.ef(),
            query.rows() / VISIT_DIVISOR);
    if (!r.complete() || r.size() < Math.min(query.k(), query.expectedMatches())) {
      return false;
    }
    query.addHits(r, false, out);
    return true;
  }
}

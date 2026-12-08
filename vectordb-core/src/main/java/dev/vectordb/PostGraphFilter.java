package dev.vectordb;

import dev.vectordb.index.HnswSearcher;
import java.util.List;

/**
 * {@link FilterStrategy#POST_FILTER}: graph search for {@code k / selectivity} live rows (times a
 * margin), then filters them; exact scan when fewer than {@code k} pass.
 */
final class PostGraphFilter implements GraphFilter {

  /** Candidates requested, as a factor of {@code k / selectivity}. */
  static final double MARGIN = 1.5;

  /** Lowest selectivity used to size the request, so that a 0 estimate stays finite. */
  private static final double MIN_SELECTIVITY = 1e-3;

  @Override
  public boolean search(FilteredGraphQuery query, List<Candidate> out) {
    double perMatch = 1 / Math.max(query.selectivity(), MIN_SELECTIVITY);
    int wanted = (int) Math.min(query.rows(), Math.ceil(query.k() * perMatch * MARGIN));
    SegmentView view = query.view();
    HnswSearcher.Result r =
        HnswSearcher.search(
            query.graph(), query.scorer(), view::isLive, wanted, Math.max(query.ef(), wanted));
    return query.addHits(r, true, out) >= query.k();
  }
}

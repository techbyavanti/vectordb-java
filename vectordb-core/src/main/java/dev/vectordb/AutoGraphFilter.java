package dev.vectordb;

import java.util.List;

/**
 * {@link FilterStrategy#AUTO}: {@link ExactGraphFilter} when the selectivity is below the limit of
 * the segment filter or at most {@code k} rows are expected to match, else {@link InGraphFilter}.
 * The limit is 3% for a sampled filter, because the exact scan reads every row
 * (`benchmarks/reports/filtered-search.md`), and 15% when the metadata index answers, because the
 * exact scan then scores only the matching rows (`benchmarks/reports/metadata-index.md`).
 */
final class AutoGraphFilter implements GraphFilter {

  private final GraphFilter exact = new ExactGraphFilter();
  private final GraphFilter inGraph = new InGraphFilter();

  @Override
  public boolean search(FilteredGraphQuery query, List<Candidate> out) {
    boolean selective =
        query.selectivity() < query.exactScanBelow() || query.expectedMatches() <= query.k();
    return (selective ? exact : inGraph).search(query, out);
  }
}

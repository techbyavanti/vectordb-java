package dev.vectordb;

import java.util.List;

/**
 * {@link FilterStrategy#AUTO}: {@link ExactGraphFilter} when the sampled selectivity is below 3% or
 * at most {@code k} rows are expected to match, else {@link InGraphFilter}. Measured on SIFT-1M
 * (`benchmarks/reports/filtered-search.md`): exact search costs the same at every selectivity
 * (about 70 ms); in-graph filtering costs 78 ms at 2% and 41 ms at 5%.
 */
final class AutoGraphFilter implements GraphFilter {

  /** Selectivity below which the exact scan is faster. */
  static final double EXACT_BELOW = 0.03;

  private final GraphFilter exact = new ExactGraphFilter();
  private final GraphFilter inGraph = new InGraphFilter();

  @Override
  public boolean search(FilteredGraphQuery query, List<Candidate> out) {
    boolean selective = query.selectivity() < EXACT_BELOW || query.expectedMatches() <= query.k();
    return (selective ? exact : inGraph).search(query, out);
  }
}

package dev.vectordb;

/**
 * How a filtered query searches a segment that has a graph (ADR-0004, decision 6). The others exist
 * to measure; {@link #AUTO} is the default. Each constant carries its implementation, so adding a
 * strategy does not change the search code.
 *
 * <p>Immutable and thread-safe.
 */
public enum FilterStrategy {
  /** {@link #EXACT} below a sampled selectivity of 3%, else {@link #IN_GRAPH} (measured). */
  AUTO(new AutoGraphFilter()),
  /** Scan every row; decode metadata only for rows that can enter the top k. */
  EXACT(new ExactGraphFilter()),
  /** Traverse the graph; collect only matching rows; exact scan when it visits too many. */
  IN_GRAPH(new InGraphFilter()),
  /** Graph search for more candidates, then filter them; exact scan when too few match. */
  POST_FILTER(new PostGraphFilter());

  // The implementations have only final fields and no mutable state. The @Immutable annotation
  // that would tell Error Prone so is not a dependency of the core module.
  @SuppressWarnings("ImmutableEnumChecker")
  private final GraphFilter graphFilter;

  FilterStrategy(GraphFilter graphFilter) {
    this.graphFilter = graphFilter;
  }

  GraphFilter graphFilter() {
    return graphFilter;
  }
}

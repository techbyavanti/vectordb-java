package dev.vectordb;

import java.util.List;

/**
 * How a filtered query searches one segment that has a graph (ADR-0004 decision 6). Each {@link
 * FilterStrategy} has one implementation, so a new strategy is a new constant and a new class; the
 * search code does not change. Implementations are stateless and thread-safe.
 */
interface GraphFilter {

  /**
   * Adds the best matching rows of the segment, with exact scores, to {@code out}.
   *
   * @return false when the caller must scan the segment exactly instead; nothing was added then
   * @throws java.io.UncheckedIOException if metadata cannot be read
   */
  boolean search(FilteredGraphQuery query, List<Candidate> out);
}

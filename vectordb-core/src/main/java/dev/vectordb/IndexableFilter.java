package dev.vectordb;

import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * A metadata filter of {@link Filters} that a {@link MetadataIndex} can answer (ADR-0004 decision
 * 7). Each operator answers for itself, so a new operator is a new implementation; the search code
 * does not change. Implementations are immutable and thread-safe.
 */
interface IndexableFilter extends Predicate<Map<String, Object>> {

  /**
   * The rows of the segment that can match, from {@code index}, or null when the index cannot
   * answer (a field without an index, or a value type that the index does not hold).
   */
  @Nullable RowMatch rows(MetadataIndex index);
}

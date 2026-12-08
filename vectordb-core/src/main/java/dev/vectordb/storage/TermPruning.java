package dev.vectordb.storage;

/**
 * Which query terms keyword search leaves out (ADR-0006). Immutable and thread-safe.
 *
 * <p>FTS5 {@code bm25()} gives a term that is in at least half of the records an IDF of 1e-6, so
 * such a term adds almost nothing to a score. But in an {@code OR} query it makes almost every
 * record match, and FTS5 scores every match before it sorts.
 */
public enum TermPruning {
  /**
   * Leave out the terms that are in at least half of the records, when at least one other term
   * stays. Scores change by at most about 1e-6 per left-out term; records that match only such
   * terms are not returned (their scores were near zero).
   */
  COMMON_TERMS,
  /** Keep every term. */
  NONE
}

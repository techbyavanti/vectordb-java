package dev.vectordb;

import java.util.BitSet;

/**
 * The rows of one segment that a metadata index gives for a filter (ADR-0004 decision 7).
 *
 * @param rows the rows that can match; every matching row is in it
 * @param exact true when every row in {@code rows} matches, so the filter need not be checked
 *     again; false when the filter must be checked on each row
 */
record RowMatch(BitSet rows, boolean exact) {

  /** Rows that match both: the intersection. Exact when both are exact. */
  RowMatch and(RowMatch other) {
    BitSet both = (BitSet) rows.clone();
    both.and(other.rows);
    return new RowMatch(both, exact && other.exact);
  }

  /** Rows that match either: the union. Exact when both are exact. */
  RowMatch or(RowMatch other) {
    BitSet either = (BitSet) rows.clone();
    either.or(other.rows);
    return new RowMatch(either, exact && other.exact);
  }

  /** The same rows, marked as needing a check of the filter on each row. */
  RowMatch inexact() {
    return exact ? new RowMatch(rows, false) : this;
  }
}

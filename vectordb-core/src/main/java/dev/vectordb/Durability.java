package dev.vectordb;

/**
 * When a write is forced to disk (ADR-0001 decision 1).
 *
 * <p>Immutable and thread-safe.
 */
public enum Durability {
  /** A write is forced, and visible to search, before it returns. */
  REQUEST,
  /**
   * A write returns after its WAL append. A background thread forces the WAL and applies the
   * waiting writes at each sync interval. A crash or a power loss can lose the writes of the last
   * interval; recovery keeps the writes up to the first lost one, and never a later one. Search
   * sees a write after the next drain. {@link DurableCollection#get} sees it at once, without a
   * drain; {@link DurableCollection#size} drains first.
   */
  INTERVAL
}

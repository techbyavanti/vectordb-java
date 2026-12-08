package dev.vectordb;

/**
 * Where compactions run (ADR-0001 decision 10). Both modes plan and commit a merge under the writer
 * lock; they differ in where the slow middle part runs (copying rows, building the graph, writing
 * the file). Immutable and thread-safe.
 */
public enum Compaction {
  /**
   * A merge thread runs the slow part without the writer lock, so writes, flushes, and searches go
   * on. Rows deleted during the merge are carried into the new segment at the commit.
   */
  BACKGROUND,
  /**
   * The flush that makes a merge due runs it, under the writer lock, before it returns. Writes
   * wait. The segment layout after each call is deterministic, which tests use.
   */
  INLINE
}

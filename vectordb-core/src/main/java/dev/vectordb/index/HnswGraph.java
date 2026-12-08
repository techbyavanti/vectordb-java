package dev.vectordb.index;

/**
 * A read-only HNSW graph over nodes {@code 0} to {@code size() - 1} (ADR-0004). Level 0 holds every
 * node; each higher level holds a subset of the level below it.
 *
 * <p>Implementations are read-only to searches, so many threads can search one graph at the same
 * time.
 */
public interface HnswGraph {

  /** Number of nodes. */
  int size();

  /** Highest level, or -1 when the graph is empty. */
  int topLevel();

  /** The node where every search starts (it is on {@link #topLevel}), or -1 when empty. */
  int entryNode();

  /** Maximum neighbors per node on levels above 0 ({@code M}); level 0 allows {@code 2 * M}. */
  int maxConnections();

  /**
   * Copies the neighbors of {@code node} on {@code level} into {@code out}.
   *
   * @param out at least {@code 2 * maxConnections()} long
   * @return the number of neighbors copied
   * @throws IllegalArgumentException if {@code node} is not on {@code level}
   */
  int neighbors(int level, int node, int[] out);
}

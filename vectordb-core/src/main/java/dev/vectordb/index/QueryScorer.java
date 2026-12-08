package dev.vectordb.index;

/**
 * Similarity of the query to a node, used to search a graph. Higher is more similar.
 *
 * <p>An implementation is used by one search on one thread, so it need not be thread-safe.
 */
@FunctionalInterface
public interface QueryScorer {
  float score(int node);
}

package dev.vectordb.index;

/**
 * Similarity of two nodes, used to build a graph. Higher is more similar.
 *
 * <p>An implementation is used by one build on one thread, so it need not be thread-safe.
 */
@FunctionalInterface
public interface NodeScorer {
  float score(int a, int b);
}

package dev.vectordb.index;

/** Similarity of two nodes, used to build a graph. Higher is more similar. */
@FunctionalInterface
public interface NodeScorer {
  float score(int a, int b);
}

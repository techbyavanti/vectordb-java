package dev.vectordb.index;

/** Similarity of the query to a node, used to search a graph. Higher is more similar. */
@FunctionalInterface
public interface QueryScorer {
  float score(int node);
}

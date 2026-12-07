package dev.vectordb.index;

import java.util.Arrays;

/**
 * Nodes visited by one search. {@link #reset} is O(1): each node keeps the generation of its last
 * visit, as hnswlib's {@code VisitedList} does, so a search does not clear a bit set of the whole
 * graph.
 */
final class VisitedSet {

  private int[] marks;
  private int generation = 1;

  VisitedSet(int capacity) {
    marks = new int[capacity];
  }

  /** Starts a new search over a graph of {@code size} nodes. */
  void reset(int size) {
    if (marks.length < size) {
      marks = new int[size];
      generation = 1;
      return;
    }
    if (++generation == Integer.MAX_VALUE) {
      Arrays.fill(marks, 0);
      generation = 1;
    }
  }

  /** Marks {@code node}; returns false when it was already visited in this search. */
  boolean add(int node) {
    if (marks[node] == generation) {
      return false;
    }
    marks[node] = generation;
    return true;
  }
}

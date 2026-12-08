package dev.vectordb;

import java.util.PriorityQueue;
import org.jspecify.annotations.Nullable;

/**
 * A search result before it is decoded: a memtable hit, or a segment row with its score.
 *
 * @param memHit the memtable hit, or null for a segment row
 * @param segment the segment of the row, or null for a memtable hit
 */
record Candidate(float score, @Nullable Hit memHit, @Nullable SegmentView segment, int row) {

  static Candidate ofRow(float score, SegmentView segment, int row) {
    return new Candidate(score, null, segment, row);
  }

  static Candidate ofMemtable(Hit hit) {
    return new Candidate(hit.score(), hit, null, 0);
  }

  /** Adds {@code c} to a min-heap of the best {@code k}, when it is among them. */
  static void offer(PriorityQueue<Candidate> heap, int k, Candidate c) {
    if (heap.size() < k) {
      heap.add(c);
    } else if (c.score() > heap.peek().score()) {
      heap.poll();
      heap.add(c);
    }
  }
}

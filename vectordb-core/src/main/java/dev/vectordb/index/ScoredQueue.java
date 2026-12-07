package dev.vectordb.index;

import java.util.Arrays;

/**
 * A binary heap of (score, node) pairs without boxing. Each pair is one {@code long}: the score as
 * a sortable int in the high 32 bits and the node in the low 32 bits, as in Lucene's {@code
 * NeighborQueue}. A min-heap pops the lowest score first; a max-heap the highest.
 */
final class ScoredQueue {

  private final boolean maxHeap;
  private long[] heap;
  private int size;

  ScoredQueue(int initialCapacity, boolean maxHeap) {
    this.heap = new long[Math.max(1, initialCapacity)];
    this.maxHeap = maxHeap;
  }

  int size() {
    return size;
  }

  void clear() {
    size = 0;
  }

  void push(float score, int node) {
    if (size == heap.length) {
      heap = Arrays.copyOf(heap, size * 2);
    }
    long v = encode(score, node);
    int i = size++;
    while (i > 0) {
      int parent = (i - 1) >>> 1;
      if (!before(v, heap[parent])) {
        break;
      }
      heap[i] = heap[parent];
      i = parent;
    }
    heap[i] = v;
  }

  /** Score at the top (lowest for a min-heap, highest for a max-heap). The queue is not empty. */
  float topScore() {
    return decodeScore(heap[0]);
  }

  int topNode() {
    return (int) heap[0];
  }

  /** Removes the top pair and returns its node. */
  int pop() {
    long top = heap[0];
    long last = heap[--size];
    int i = 0;
    int half = size >>> 1;
    while (i < half) {
      int child = 2 * i + 1;
      int right = child + 1;
      if (right < size && before(heap[right], heap[child])) {
        child = right;
      }
      if (!before(heap[child], last)) {
        break;
      }
      heap[i] = heap[child];
      i = child;
    }
    if (size > 0) {
      heap[i] = last;
    }
    return (int) top;
  }

  /** Node at heap position {@code i}, in no order. */
  int nodeAt(int i) {
    return (int) heap[i];
  }

  /** Score at heap position {@code i}, in no order. */
  float scoreAt(int i) {
    return decodeScore(heap[i]);
  }

  private boolean before(long a, long b) {
    return maxHeap ? a > b : a < b;
  }

  private static long encode(float score, int node) {
    return ((long) toSortableInt(score) << 32) | (node & 0xFFFFFFFFL);
  }

  private static float decodeScore(long v) {
    return fromSortableInt((int) (v >> 32));
  }

  /** Float bits mapped so that int order equals float order (Lucene {@code NumericUtils}). */
  private static int toSortableInt(float f) {
    int bits = Float.floatToIntBits(f);
    return bits ^ ((bits >> 31) & 0x7FFFFFFF);
  }

  private static float fromSortableInt(int i) {
    return Float.intBitsToFloat(i ^ ((i >> 31) & 0x7FFFFFFF));
  }
}

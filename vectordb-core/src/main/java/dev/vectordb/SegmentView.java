package dev.vectordb;

import dev.vectordb.storage.DeletedRows;
import dev.vectordb.storage.Segment;
import java.util.BitSet;

/**
 * One segment as a snapshot sees it: the segment, its committed deleted rows, and the rows deleted
 * since (pending). The bit sets are never changed after publication, so a view is safe to read from
 * many threads.
 */
record SegmentView(SegmentRef ref, DeletedRows deleted, BitSet pending) {

  Segment segment() {
    return ref.segment;
  }

  long id() {
    return ref.segment.id();
  }

  boolean isLive(int row) {
    return !deleted.isDeleted(row) && !pending.get(row);
  }
}

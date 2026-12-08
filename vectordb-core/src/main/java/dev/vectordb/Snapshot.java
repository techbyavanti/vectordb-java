package dev.vectordb;

import java.io.IOException;
import java.util.List;

/**
 * The memtable and the segment views that one search uses. A search acquires the snapshot before it
 * leaves the state lock and releases it at the end, so no segment file closes under it.
 */
record Snapshot(VectorCollection memtable, List<SegmentView> segments) {
  Snapshot {
    segments = List.copyOf(segments);
  }

  void acquire() {
    int done = 0;
    try {
      for (SegmentView v : segments) {
        v.ref().acquire();
        done++;
      }
    } catch (RuntimeException e) {
      for (int i = 0; i < done; i++) {
        try {
          segments.get(i).ref().release();
        } catch (IOException releaseFailure) {
          e.addSuppressed(releaseFailure);
        }
      }
      throw e;
    }
  }

  void release() throws IOException {
    IOException first = null;
    for (SegmentView v : segments) {
      try {
        v.ref().release();
      } catch (IOException e) {
        if (first == null) {
          first = e;
        } else {
          first.addSuppressed(e);
        }
      }
    }
    if (first != null) {
      throw first;
    }
  }
}

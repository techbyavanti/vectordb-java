package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.vectordb.storage.Manifest.SegmentEntry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompactionPolicyTest {

  private static SegmentEntry seg(long id, int rows, int deleted) {
    return new SegmentEntry(id, rows, deleted == 0 ? 0 : 1, deleted);
  }

  @Test
  void nothingToDoBelowTheTierSize() {
    List<SegmentEntry> s = List.of(seg(1, 100, 0), seg(2, 100, 0), seg(3, 100, 0));
    assertEquals(List.of(), CompactionPolicy.select(s, 100, 4));
  }

  @Test
  void aFullTierMergesItsSmallestSegments() {
    List<SegmentEntry> s = new ArrayList<>();
    for (long id = 1; id <= 5; id++) {
      s.add(seg(id, id == 2 ? 100 : 40, 0)); // all below the floor: one tier
    }
    assertEquals(List.of(1L, 3L, 4L, 5L), CompactionPolicy.select(s, 100, 4));
  }

  /** A large segment is in a higher tier, so small flushes never rewrite it. */
  @Test
  void largeSegmentsAreNotRewrittenWithSmallOnes() {
    List<SegmentEntry> s = new ArrayList<>();
    s.add(seg(1, 1600, 0)); // tier 2 at floor 100, 4 per tier
    for (long id = 2; id <= 4; id++) {
      s.add(seg(id, 100, 0));
    }
    assertEquals(List.of(), CompactionPolicy.select(s, 100, 4));
    s.add(seg(5, 100, 0));
    assertEquals(List.of(2L, 3L, 4L, 5L), CompactionPolicy.select(s, 100, 4));
  }

  @Test
  void liveRowsDecideTheTier() {
    List<SegmentEntry> s = new ArrayList<>();
    s.add(seg(1, 1600, 1500)); // 100 live rows: tier 0, and 94% deleted
    for (long id = 2; id <= 4; id++) {
      s.add(seg(id, 100, 0));
    }
    assertEquals(List.of(1L, 2L, 3L, 4L), CompactionPolicy.select(s, 100, 4));
  }

  @Test
  void aSegmentWithManyDeletesIsRewrittenAlone() {
    List<SegmentEntry> s = List.of(seg(1, 100, 20), seg(2, 100, 21), seg(3, 100, 50));
    assertEquals(List.of(3L), CompactionPolicy.select(s, 100, 8));
    assertEquals(
        List.of(), CompactionPolicy.select(List.of(seg(1, 100, 20)), 100, 8), "20% is allowed");
  }
}

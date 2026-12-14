package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Scroll through the records in ID order (plan Phase 6 item 1). */
class DurableCollectionScrollTest {

  private static final int DIM = 8;

  @TempDir Path dir;

  private static float[] randomVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static VectorRecord rec(String id, float[] v, int group) {
    return new VectorRecord(id, v, Map.of("group", group), "text of " + id);
  }

  /** Reads all pages and returns the records in the order the pages gave them. */
  private static List<VectorRecord> scrollAll(
      DurableCollection c, int limit, @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    List<VectorRecord> all = new ArrayList<>();
    String after = null;
    do {
      RecordPage page = c.scroll(after, limit, filter);
      assertTrue(page.records().size() <= limit);
      all.addAll(page.records());
      after = page.next();
    } while (after != null);
    return all;
  }

  private static void assertSameRecords(
      NavigableMap<String, VectorRecord> want, List<VectorRecord> got) {
    assertEquals(List.copyOf(want.keySet()), got.stream().map(VectorRecord::id).toList());
    for (VectorRecord r : got) {
      VectorRecord w = Objects.requireNonNull(want.get(r.id()), r.id());
      assertArrayEquals(w.vector(), r.vector(), r.id());
      assertEquals(w.metadata(), r.metadata(), r.id());
      assertEquals(w.text(), r.text(), r.id());
    }
  }

  /**
   * Writes records over many flushes and compactions, with updates of flushed IDs and deletes, and
   * keeps the newest version of each ID in a sorted map, the oracle.
   */
  private static NavigableMap<String, VectorRecord> writeMixed(DurableCollection c, Random rnd)
      throws IOException {
    NavigableMap<String, VectorRecord> expected = new TreeMap<>();
    for (int batch = 0; batch < 12; batch++) {
      List<VectorRecord> recs = new ArrayList<>();
      for (int i = 0; i < 25; i++) {
        String id = "id-" + rnd.nextInt(200);
        recs.add(rec(id, randomVector(rnd), rnd.nextInt(3)));
      }
      c.upsert(recs);
      recs.forEach(r -> expected.put(r.id(), r));
      List<String> gone = List.of("id-" + rnd.nextInt(200), "id-" + rnd.nextInt(200));
      c.delete(gone);
      gone.forEach(expected::remove);
    }
    return expected;
  }

  @Test
  void pagesReturnEachLiveRecordOnceInIdOrder() throws IOException {
    Random rnd = new Random(41);
    try (DurableCollection c =
        DurableCollection.open(
            dir, DIM, Metric.L2, new CollectionOptions(40, 3).withCompaction(Compaction.INLINE))) {
      NavigableMap<String, VectorRecord> expected = writeMixed(c, rnd);
      assertTrue(c.manifest().segments().size() > 0, "some records are in segments");
      for (int limit : new int[] {1, 7, 50, 1_000}) {
        assertSameRecords(expected, scrollAll(c, limit, null));
      }
    }
  }

  @Test
  void filterReturnsOnlyAndAllMatchingRecords() throws IOException {
    Random rnd = new Random(42);
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(40, 3))) {
      NavigableMap<String, VectorRecord> expected = writeMixed(c, rnd);
      Predicate<Map<String, Object>> groupOne = m -> Integer.valueOf(1).equals(m.get("group"));
      expected.values().removeIf(r -> !groupOne.test(r.metadata()));
      assertSameRecords(expected, scrollAll(c, 5, groupOne));
    }
  }

  @Test
  void sparseFilterReadsPastTheFirstChunk() throws IOException {
    Random rnd = new Random(43);
    int count = RecordScan.MIN_CHUNK * 3;
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(1_000))) {
      List<VectorRecord> recs = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        recs.add(rec(String.format("r%05d", i), randomVector(rnd), i % 1_000 == 999 ? 1 : 0));
      }
      c.upsert(recs);
      List<VectorRecord> got = scrollAll(c, 2, m -> Integer.valueOf(1).equals(m.get("group")));
      assertEquals(
          List.of("r00999", "r01999", "r02999"), got.stream().map(VectorRecord::id).toList());
    }
  }

  @Test
  void lastPageHasNoNextAlsoWhenTheCountIsAMultipleOfTheLimit() throws IOException {
    Random rnd = new Random(44);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      RecordPage empty = c.scroll(null, 10, null);
      assertTrue(empty.records().isEmpty());
      assertTrue(empty.isLast());
      c.upsert(
          List.of(
              rec("a", randomVector(rnd), 0),
              rec("b", randomVector(rnd), 0),
              rec("c", randomVector(rnd), 0),
              rec("d", randomVector(rnd), 0)));
      RecordPage first = c.scroll(null, 2, null);
      assertEquals("b", first.next());
      RecordPage second = c.scroll(first.next(), 2, null);
      assertEquals(List.of("c", "d"), second.records().stream().map(VectorRecord::id).toList());
      assertNull(second.next());
    }
  }

  @Test
  void nonPositiveLimitIsRejected() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertThrows(IllegalArgumentException.class, () -> c.scroll(null, 0, null));
    }
  }

  /**
   * A writer adds records with new IDs and flushes and compacts while a reader scrolls. The records
   * that no write touches come once each, in ID order, in every scroll.
   */
  @Test
  void scrollDuringWritesFlushesAndCompactions() throws Exception {
    Random rnd = new Random(45);
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(50, 2))) {
      NavigableMap<String, VectorRecord> stable = new TreeMap<>();
      List<VectorRecord> recs = new ArrayList<>();
      for (int i = 0; i < 300; i++) {
        VectorRecord r = rec(String.format("s%04d", i), randomVector(rnd), 0);
        recs.add(r);
        stable.put(r.id(), r);
      }
      c.upsert(recs);
      ExecutorService pool = Executors.newSingleThreadExecutor();
      try {
        Future<?> writes =
            pool.submit(() -> {
              Random w = new Random(46);
              for (int i = 0; i < 400; i++) {
                c.upsert(List.of(rec(String.format("n%04d", i), randomVector(w), 1)));
              }
              return null;
            });
        while (!writes.isDone()) {
          List<VectorRecord> got = scrollAll(c, 13, m -> Integer.valueOf(0).equals(m.get("group")));
          assertSameRecords(stable, got);
        }
        writes.get();
      } finally {
        pool.shutdownNow();
      }
      assertEquals(700, scrollAll(c, 100, null).size());
    }
  }
}

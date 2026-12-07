package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vectordb.DurableCollection.CrashPoint;
import dev.vectordb.DurableCollection.Options;
import dev.vectordb.storage.Manifest.SegmentEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DurableCollectionTest {

  @TempDir Path dir;

  private static final int DIM = 16;

  private static float[] randomVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static VectorRecord rec(String id, float[] v, int group) {
    return new VectorRecord(id, v, Map.of("group", group));
  }

  private static float[] unit(int axis) {
    float[] v = new float[DIM];
    v[axis] = 1f;
    return v;
  }

  /** Top-k of the durable collection must equal the in-memory reference (brute force). */
  private static void assertSameResults(
      VectorCollection expected, DurableCollection actual, Random rnd) throws IOException {
    assertEquals(expected.size(), actual.size());
    for (int i = 0; i < 20; i++) {
      float[] q = randomVector(rnd);
      for (boolean filtered : new boolean[] {false, true}) {
        List<Hit> want =
            expected.search(
                q, 10, filtered ? m -> Integer.valueOf(1).equals(m.get("group")) : null);
        List<Hit> got =
            actual.search(q, 10, filtered ? m -> Integer.valueOf(1).equals(m.get("group")) : null);
        assertEquals(ids(want), ids(got), "query " + i + " filtered=" + filtered);
        for (int h = 0; h < want.size(); h++) {
          assertEquals(want.get(h).score(), got.get(h).score(), 1e-4);
          assertEquals(want.get(h).metadata(), got.get(h).metadata());
        }
      }
    }
  }

  private static List<String> ids(List<Hit> hits) {
    return hits.stream().map(Hit::id).toList();
  }

  /**
   * Random upserts, updates of flushed IDs, and deletes over many flushes. Results match brute
   * force before and after a reopen.
   */
  @ParameterizedTest
  @EnumSource(Metric.class)
  void matchesBruteForceAcrossMemtableSegmentsAndReopen(Metric metric) throws IOException {
    Random rnd = new Random(11);
    VectorCollection expected = new VectorCollection(DIM, metric);
    Options small = new Options(300);
    try (DurableCollection c = DurableCollection.open(dir, DIM, metric, small)) {
      for (int batch = 0; batch < 40; batch++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
          int id = rnd.nextInt(1500); // repeats: updates of IDs in older segments
          recs.add(rec("id-" + id, randomVector(rnd), id % 3));
        }
        expected.upsert(recs);
        c.upsert(recs);
        List<String> gone = List.of("id-" + rnd.nextInt(1500), "id-" + rnd.nextInt(1500));
        assertEquals(expected.delete(gone), c.delete(gone));
      }
      assertTrue(c.manifest().segments().size() > 3, "several flushes happened");
      assertSameResults(expected, c, rnd);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, metric, small)) {
      assertSameResults(expected, c, rnd);
      c.flush();
      assertSameResults(expected, c, rnd);
    }
  }

  /** Plan acceptance: an upsert of a flushed ID returns only the new version. */
  @Test
  void updateOfFlushedIdReturnsOnlyTheNewVersion() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      c.upsert(List.of(rec("a", unit(0), 1)));
      c.flush();
      c.upsert(List.of(rec("a", unit(1), 2)));
      assertOnlyNewVersion(c); // new version in the memtable, old one in a segment
      c.flush();
      assertOnlyNewVersion(c); // both versions in segments
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      assertOnlyNewVersion(c); // after recovery
    }
  }

  private static void assertOnlyNewVersion(DurableCollection c) throws IOException {
    assertEquals(1, c.size());
    assertArrayEquals(unit(1), c.get("a").orElseThrow().vector());
    assertEquals(2, c.get("a").orElseThrow().metadata().get("group"));
    List<Hit> hits = c.search(unit(0), 5, null);
    assertEquals(1, hits.size(), "the old version must not appear");
    assertEquals(0f, hits.get(0).score());
  }

  @Test
  void deleteHidesAFlushedRecordEverywhere() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      c.upsert(List.of(rec("a", unit(0), 1), rec("b", unit(1), 1)));
      c.flush();
      assertEquals(1, c.delete(List.of("a", "a", "missing")));
      assertFalse(c.get("a").isPresent());
      assertEquals(List.of("b"), ids(c.search(unit(0), 5, null)));
      c.flush();
      assertEquals(List.of("b"), ids(c.search(unit(0), 5, null)));
      assertEquals(0, c.delete(List.of("a")));
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      assertFalse(c.get("a").isPresent());
      assertEquals(1, c.size());
    }
  }

  @Test
  void unflushedWritesSurviveAReopen() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      c.upsert(List.of(rec("a", unit(2), 7)));
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertArrayEquals(unit(2), c.get("a").orElseThrow().vector());
      c.upsert(List.of(rec("b", unit(3), 7)));
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertEquals(2, c.size());
      assertEquals(0, c.manifest().segments().size(), "nothing was flushed");
    }
  }

  /** Each flush writes a new deleted-rows generation and removes the old one. */
  @Test
  void flushReplacesDeletedRowsFilesUntilCompactionRewritesTheSegment() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      List<VectorRecord> recs = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        recs.add(rec("id-" + i, unit(i), 1));
      }
      c.upsert(recs);
      c.flush();
      c.delete(List.of("id-0"));
      c.flush(); // 10% deleted
      assertEquals(
          Set.of("collection.db", "seg_1.seg", "seg_1.del_1", "wal_00000000000000000012.log"),
          dataFiles());
      c.delete(List.of("id-1"));
      c.flush(); // 20% deleted: the limit, no compaction yet
      assertEquals(
          Set.of("collection.db", "seg_1.seg", "seg_1.del_2", "wal_00000000000000000013.log"),
          dataFiles());
      c.delete(List.of("id-2"));
      c.flush(); // 30% deleted: segment 1 is rewritten without its deleted rows
      assertEquals(
          Set.of("collection.db", "seg_2.seg", "wal_00000000000000000014.log"), dataFiles());
      assertEquals(7, c.size());
      assertEquals(List.of(new SegmentEntry(2, 7, 0, 0)), c.manifest().segments());
    }
  }

  /** Plan acceptance: a compaction rewrites only its input segments. */
  @Test
  void compactionRewritesOnlyItsInputSegments() throws IOException {
    Random rnd = new Random(5);
    List<VectorRecord> big = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      big.add(rec("big-" + i, randomVector(rnd), 0));
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, new Options(100, 3))) {
      c.upsert(big); // flushes one segment of 100 rows
    }
    byte[] bigSegment = Files.readAllBytes(dir.resolve("seg_1.seg"));

    List<CrashPoint> writes = new ArrayList<>();
    DurableCollection.FaultInjector count =
        p -> {
          if (p == CrashPoint.AFTER_SEGMENT_WRITE || p == CrashPoint.AFTER_COMPACTION_WRITE) {
            writes.add(p);
          }
        };
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.DOT, new Options(10, 3), count)) {
      for (int s = 0; s < 3; s++) {
        List<VectorRecord> small = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
          small.add(rec("small-" + s + "-" + i, randomVector(rnd), 1));
        }
        c.upsert(small); // each batch flushes one segment of 10 rows
      }
      assertEquals(
          List.of(
              CrashPoint.AFTER_SEGMENT_WRITE,
              CrashPoint.AFTER_SEGMENT_WRITE,
              CrashPoint.AFTER_SEGMENT_WRITE,
              CrashPoint.AFTER_COMPACTION_WRITE),
          writes,
          "three flushes, then one merge of the three small segments");
      assertEquals(
          List.of(new SegmentEntry(1, 100, 0, 0), new SegmentEntry(5, 30, 0, 0)),
          c.manifest().segments());
      assertEquals(130, c.size());
    }
    assertArrayEquals(bigSegment, Files.readAllBytes(dir.resolve("seg_1.seg")));
  }

  /**
   * A compaction while the memtable holds a newer version of a copied row: the pending tombstone
   * moves with the row to the merged segment.
   */
  @Test
  void compactionKeepsPendingTombstones() throws IOException {
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    Random rnd = new Random(8);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, new Options(10, 4))) {
      for (int s = 0; s < 3; s++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
          recs.add(rec("id-" + s + "-" + i, randomVector(rnd), i % 2));
        }
        c.upsert(recs);
        expected.upsert(recs);
      }
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, new Options(10, 3))) {
      List<VectorRecord> update = List.of(rec("id-0-3", randomVector(rnd), 1));
      c.upsert(update);
      expected.upsert(update);
      c.delete(List.of("id-2-9"));
      expected.delete(List.of("id-2-9"));
      assertEquals(1, c.compact()); // memtable not empty: both versions of id-0-3 are live data
      assertEquals(1, c.manifest().segments().size());
      assertSameResults(expected, c, rnd);
      c.flush();
      assertSameResults(expected, c, rnd);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, new Options(10, 3))) {
      assertSameResults(expected, c, rnd);
    }
  }

  /** ADR-0001 crash points of a compaction. */
  @ParameterizedTest
  @EnumSource(
      value = CrashPoint.class,
      names = {"AFTER_COMPACTION_WRITE", "AFTER_COMPACTION_COMMIT"})
  void recoversFromACrashDuringCompaction(CrashPoint point) throws IOException {
    VectorCollection expected = new VectorCollection(DIM, Metric.COSINE);
    Random rnd = new Random(4);
    boolean[] armed = {true};
    DurableCollection.FaultInjector crash =
        p -> {
          if (p == point && armed[0]) {
            armed[0] = false;
            throw new IOException("simulated crash at " + p);
          }
        };
    Options options = new Options(10, 3);
    DurableCollection c = DurableCollection.open(dir, DIM, Metric.COSINE, options, crash);
    try {
      for (int s = 0; s < 3; s++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
          recs.add(rec("id-" + s + "-" + i, randomVector(rnd), i % 2));
        }
        expected.upsert(recs);
        if (s == 2) {
          List<VectorRecord> update = List.of(rec("id-0-1", randomVector(rnd), 0));
          c.upsert(update);
          expected.upsert(update);
          c.delete(List.of("id-1-1"));
          expected.delete(List.of("id-1-1"));
        }
        c.upsert(recs); // the third flush starts the compaction, which crashes
      }
    } catch (IOException e) {
      // the simulated crash
    } finally {
      c.close();
    }
    assertFalse(armed[0], "the crash point was reached");

    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.COSINE, options)) {
      assertSameResults(expected, reopened, rnd);
      reopened.compact();
      assertSameResults(expected, reopened, rnd);
      assertEquals(1, reopened.manifest().segments().size());
      assertEquals(reopened.manifest().fileNames(), segmentFiles());
    }
    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.COSINE, options)) {
      assertSameResults(expected, reopened, rnd);
    }
  }

  private Set<String> segmentFiles() throws IOException {
    Set<String> all = new java.util.HashSet<>(dataFiles());
    all.removeIf(n -> !n.startsWith("seg_"));
    return all;
  }

  @Test
  void anotherDimensionOrMetricIsRefused() throws IOException {
    DurableCollection.open(dir, DIM, Metric.DOT).close();
    assertThrows(IllegalArgumentException.class, () -> DurableCollection.open(dir, 8, Metric.DOT));
    assertThrows(IllegalArgumentException.class, () -> DurableCollection.open(dir, DIM, Metric.L2));
  }

  @Test
  void invalidBatchWritesNothing() throws IOException {
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT)) {
      List<VectorRecord> bad =
          List.of(
              rec("a", unit(0), 1),
              new VectorRecord("b", unit(1), Map.of("when", java.time.Instant.EPOCH)));
      assertThrows(IllegalArgumentException.class, () -> c.upsert(bad));
      assertThrows(
          IllegalArgumentException.class, () -> c.upsert(List.of(rec("c", new float[3], 1))));
      assertEquals(0, c.size());
      c.upsert(List.of(rec("a", unit(0), 1))); // the collection is still usable
      assertEquals(1, c.size());
    }
  }

  /**
   * ADR-0001 crash points. A crash is simulated by an exception at the point, then a close (which
   * rolls back an open SQLite transaction and writes nothing new), then a reopen. Every
   * acknowledged write must be there, with no duplicate and no lost delete.
   */
  @ParameterizedTest
  @EnumSource(
      value = CrashPoint.class,
      names = {"AFTER_WAL_SYNC", "AFTER_SEGMENT_WRITE", "BEFORE_COMMIT", "AFTER_COMMIT"})
  void recoversFromACrashAt(CrashPoint point) throws IOException {
    VectorCollection expected = new VectorCollection(DIM, Metric.DOT);
    Random rnd = new Random(3);
    Options options = new Options(1000);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      List<VectorRecord> first = new ArrayList<>();
      for (int i = 0; i < 100; i++) {
        first.add(rec("id-" + i, randomVector(rnd), i % 3));
      }
      c.upsert(first);
      expected.upsert(first);
      c.flush();
    }

    boolean[] armed = {true};
    DurableCollection.FaultInjector crash =
        p -> {
          if (p == point && armed[0]) {
            armed[0] = false;
            throw new IOException("simulated crash at " + p);
          }
        };
    DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options, crash);
    // An update and a delete of flushed IDs: both need a new deleted-rows generation.
    List<VectorRecord> update = List.of(rec("id-5", randomVector(rnd), 1));
    List<String> delete = List.of("id-6");
    try {
      c.upsert(update);
      c.delete(delete);
      c.flush();
    } catch (IOException e) {
      // the simulated crash
    } finally {
      c.close();
    }
    assertFalse(armed[0], "the crash point was reached");
    // AFTER_WAL_SYNC fails the first upsert after its WAL frame is durable: recovery replays it.
    // The delete was then never sent.
    expected.upsert(update);
    if (point != CrashPoint.AFTER_WAL_SYNC) {
      expected.delete(delete);
    }

    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      assertSameResults(expected, reopened, rnd);
      reopened.flush();
      assertSameResults(expected, reopened, rnd);
    }
    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      assertSameResults(expected, reopened, rnd);
      Set<String> files = dataFiles();
      for (String f : files) {
        assertTrue(
            f.equals("collection.db")
                || reopened.manifest().fileNames().contains(f)
                || f.startsWith("wal_"),
            "no file left over from the crash: " + f);
      }
      assertEquals(1, files.stream().filter(f -> f.startsWith("wal_")).count());
    }
  }

  private Set<String> dataFiles() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files
          .map(p -> p.getFileName().toString())
          .filter(n -> !n.startsWith("collection.db-")) // SQLite's own -wal and -shm files
          .collect(java.util.stream.Collectors.toSet());
    }
  }
}

package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vectordb.DurableCollection.CrashPoint;
import dev.vectordb.storage.Manifest.SegmentEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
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
    CollectionOptions small = new CollectionOptions(300);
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

  /**
   * Plan acceptance: results match brute force on 100,000 vectors (float32), with the default
   * options (10 flushes and the compactions they start), "per interval" durability, updates and
   * deletes of flushed IDs, and a reopen. Scores must match at every rank, so two IDs may change
   * places only when their scores are equal to within float rounding.
   */
  @Test
  void matchesBruteForceOn100kVectors() throws IOException {
    Random rnd = new Random(100_000);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    CollectionOptions options =
        CollectionOptions.defaults()
            .withDurability(Durability.INTERVAL, CollectionOptions.DEFAULT_SYNC_INTERVAL)
            .withHnsw(HnswOptions.OFF); // exact search: results must equal brute force
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      for (int start = 0; start < 100_000; start += 1000) {
        List<VectorRecord> recs = new ArrayList<>(1000);
        for (int i = start; i < start + 1000; i++) {
          recs.add(rec("id-" + i, randomVector(rnd), i % 3));
        }
        expected.upsert(recs);
        c.upsert(recs);
      }
      List<VectorRecord> updates = new ArrayList<>();
      List<String> deletes = new ArrayList<>();
      for (int i = 0; i < 5000; i++) {
        updates.add(rec("id-" + rnd.nextInt(100_000), randomVector(rnd), 1));
        deletes.add("id-" + rnd.nextInt(100_000));
      }
      expected.upsert(updates);
      c.upsert(updates);
      assertEquals(expected.delete(deletes), c.delete(deletes));
      assertTrue(c.manifest().segments().size() > 1, "flushed to segments");
      assertSameTopK(expected, c, rnd);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      assertSameTopK(expected, c, rnd);
    }
  }

  private static void assertSameTopK(
      VectorCollection expected, DurableCollection actual, Random rnd) throws IOException {
    assertEquals(expected.size(), actual.size());
    for (int i = 0; i < 20; i++) {
      float[] q = randomVector(rnd);
      for (boolean filtered : new boolean[] {false, true}) {
        java.util.function.Predicate<Map<String, Object>> f =
            filtered ? m -> Integer.valueOf(1).equals(m.get("group")) : null;
        List<Hit> want = expected.search(q, 10, f);
        List<Hit> got = actual.search(q, 10, f);
        assertEquals(want.size(), got.size());
        for (int h = 0; h < want.size(); h++) {
          float score = want.get(h).score();
          assertEquals(score, got.get(h).score(), 1e-4 * Math.max(1, Math.abs(score)));
        }
        // Equal scores at every rank prove the order up to ties; also no stale or deleted record.
        assertEquals(got.size(), Set.copyOf(ids(got)).size(), "no duplicate ID");
        for (Hit hit : got) {
          assertTrue(expected.get(hit.id()).isPresent(), "live record: " + hit.id());
        }
      }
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
    try (DurableCollection c =
        DurableCollection.open(
            dir, DIM, Metric.DOT, CollectionOptions.defaults().withCompaction(Compaction.INLINE))) {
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
    try (DurableCollection c =
        DurableCollection.open(
            dir,
            DIM,
            Metric.DOT,
            new CollectionOptions(100, 3).withCompaction(Compaction.INLINE))) {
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
        DurableCollection.open(
            dir,
            DIM,
            Metric.DOT,
            new CollectionOptions(10, 3).withCompaction(Compaction.INLINE),
            count)) {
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
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(10, 4))) {
      for (int s = 0; s < 3; s++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
          recs.add(rec("id-" + s + "-" + i, randomVector(rnd), i % 2));
        }
        c.upsert(recs);
        expected.upsert(recs);
      }
    }
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(10, 3))) {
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
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(10, 3))) {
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
    CollectionOptions options = new CollectionOptions(10, 3).withCompaction(Compaction.INLINE);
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

  /** Plan item 13: text is stored with the record and survives flush, reopen, and compaction. */
  @Test
  void textSurvivesFlushReopenAndCompaction() throws IOException {
    CollectionOptions options = new CollectionOptions(10, 2).withCompaction(Compaction.INLINE);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      c.upsert(List.of(new VectorRecord("a", unit(0), Map.of(), "a café in Zürich")));
      assertEquals("a café in Zürich", c.get("a").orElseThrow().text(), "in the memtable");
      c.flush();
      assertEquals("a café in Zürich", c.get("a").orElseThrow().text(), "in a segment");
      c.upsert(List.of(new VectorRecord("b", unit(1), Map.of())));
      c.flush(); // two segments: they merge
      assertEquals(1, c.manifest().segments().size());
      assertEquals(null, c.get("b").orElseThrow().text());
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      assertEquals("a café in Zürich", c.get("a").orElseThrow().text(), "after reopen");
      c.upsert(List.of(new VectorRecord("a", unit(0), Map.of(), null)));
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      assertEquals(null, c.get("a").orElseThrow().text(), "an update without text clears it");
    }
  }

  /** Dimension j has scale 10^(j % 5 - 2): ranges from 0.01 to 100. */
  private static float[] mixedRangeVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) (rnd.nextGaussian() * Math.pow(10, j % 5 - 2));
    }
    return v;
  }

  /**
   * Plan acceptance (ADR-0005): with int8 storage and rerank, recall@10 is within 1 point of
   * float32 exact, on data whose dimensions have different ranges.
   */
  @ParameterizedTest
  @EnumSource(Metric.class)
  void int8WithRerankKeepsRecallOnMixedRanges(Metric metric) throws IOException {
    Random rnd = new Random(21);
    VectorCollection exact = new VectorCollection(DIM, metric);
    CollectionOptions int8 = new CollectionOptions(1000, 8).withStorage(VectorStorage.INT8, 4);
    try (DurableCollection c = DurableCollection.open(dir, DIM, metric, int8)) {
      for (int b = 0; b < 5; b++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
          recs.add(rec("id-" + b + "-" + i, mixedRangeVector(rnd), i % 2));
        }
        c.upsert(recs); // five flushes of 1,000 rows, each with int8 codes
        exact.upsert(recs);
      }
    }
    double withRerank = recallAt10(dir, metric, int8, exact, new Random(5));
    double without =
        recallAt10(dir, metric, int8.withStorage(VectorStorage.INT8, 0), exact, new Random(5));
    assertTrue(withRerank >= 0.99, metric + " recall@10 with rerank: " + withRerank);
    assertTrue(without <= withRerank, metric + " recall@10 without rerank: " + without);
  }

  private static double recallAt10(
      Path dir, Metric metric, CollectionOptions options, VectorCollection exact, Random rnd)
      throws IOException {
    double sum = 0;
    int queries = 100;
    try (DurableCollection c = DurableCollection.open(dir, DIM, metric, options)) {
      assertTrue(c.manifest().segments().stream().allMatch(e -> e.rows() > 0));
      for (int i = 0; i < queries; i++) {
        float[] q = mixedRangeVector(rnd);
        Set<String> want = new java.util.HashSet<>(ids(exact.search(q, 10, null)));
        long found = c.search(q, 10, null).stream().filter(h -> want.contains(h.id())).count();
        sum += found / 10.0;
      }
    }
    return sum / queries;
  }

  @Test
  void storageCannotChangeAfterCreate() throws IOException {
    DurableCollection.open(dir, DIM, Metric.DOT).close();
    CollectionOptions int8 = CollectionOptions.defaults().withStorage(VectorStorage.INT8, 4);
    assertThrows(
        IllegalArgumentException.class, () -> DurableCollection.open(dir, DIM, Metric.DOT, int8));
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
    CollectionOptions options = new CollectionOptions(1000);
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

  /**
   * "Per interval": a write returns before the force. {@code get} sees it at once without a drain,
   * {@code size} drains first, and search sees the write after a drain. A long interval keeps the
   * background thread out of the first part; a short one shows that it drains with no call.
   */
  @Test
  void intervalWritesAreReadableAfterADrain() throws Exception {
    CollectionOptions hourly =
        new CollectionOptions(1000).withDurability(Durability.INTERVAL, Duration.ofHours(1));
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, hourly)) {
      c.upsert(List.of(rec("a", unit(0), 1)));
      assertTrue(c.search(unit(0), 1, null).isEmpty(), "not visible to search before a drain");
      assertTrue(c.get("a").isPresent(), "get sees an undrained write");
      assertTrue(c.search(unit(0), 1, null).isEmpty(), "get does not drain");
      assertEquals(0, c.delete(List.of("never-written")));
      assertEquals(1, c.size(), "size drains first");
      assertEquals(List.of("a"), ids(c.search(unit(0), 1, null)));
    }
    CollectionOptions fast =
        new CollectionOptions(1000).withDurability(Durability.INTERVAL, Duration.ofMillis(5));
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, fast)) {
      c.upsert(List.of(rec("b", unit(1), 1)));
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (!ids(c.search(unit(1), 1, null)).equals(List.of("b"))
          && System.nanoTime() < deadline) {
        Thread.sleep(5);
      }
      assertEquals(List.of("b"), ids(c.search(unit(1), 1, null)), "the background drain ran");
    }
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.DOT, new CollectionOptions(1000))) {
      assertEquals(2, c.size(), "close drained the last writes");
    }
  }

  /**
   * A crash in "per interval" mode can lose any page written after the last force. The directory is
   * copied while the collection is open, so the copy holds writes that were never forced, and one
   * byte in the middle of its WAL is changed. Recovery keeps exactly the writes before the bad
   * frame, and the collection is usable after it.
   */
  @Test
  void intervalCrashKeepsTheWritesBeforeTheFirstLostFrame() throws IOException {
    CollectionOptions hourly =
        new CollectionOptions(1000).withDurability(Durability.INTERVAL, Duration.ofHours(1));
    Path crashed = dir.resolve("crashed");
    Path live = dir.resolve("live");
    int writes = 20;
    try (DurableCollection c = DurableCollection.open(live, DIM, Metric.DOT, hourly)) {
      for (int i = 0; i < writes; i++) {
        c.upsert(List.of(rec(String.format("id-%02d", i), unit(i % DIM), 1)));
      }
      Files.createDirectories(crashed);
      try (Stream<Path> files = Files.list(live)) {
        for (Path f : files.toList()) {
          Files.copy(f, crashed.resolve(f.getFileName()));
        }
      }
    }
    Path wal;
    try (Stream<Path> files = Files.list(crashed)) {
      wal = files.filter(f -> f.getFileName().toString().startsWith("wal_")).findFirst().get();
    }
    byte[] bytes = Files.readAllBytes(wal);
    assertEquals(0, bytes.length % writes, "equal frames");
    int frame = bytes.length / writes;
    int lostFrame = 7;
    bytes[lostFrame * frame + frame / 2] ^= 0x5A;
    Files.write(wal, bytes);

    try (DurableCollection c = DurableCollection.open(crashed, DIM, Metric.DOT, hourly)) {
      assertEquals(lostFrame, c.size());
      for (int i = 0; i < writes; i++) {
        assertEquals(i < lostFrame, c.get(String.format("id-%02d", i)).isPresent(), "id-" + i);
      }
      c.upsert(List.of(rec("after", unit(0), 1)));
    }
    try (DurableCollection c =
        DurableCollection.open(crashed, DIM, Metric.DOT, new CollectionOptions(1000))) {
      assertEquals(lostFrame + 1, c.size(), "the truncated WAL replays without an error");
    }
  }

  /** "Per interval": repeated updates of few IDs drain at the limit, but do not flush. */
  @Test
  void intervalUpdatesOfFewIdsDoNotFlush() throws IOException {
    CollectionOptions hourly =
        new CollectionOptions(100).withDurability(Durability.INTERVAL, Duration.ofHours(1));
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, hourly)) {
      for (int i = 0; i < 1000; i++) {
        c.upsert(List.of(rec("id-" + i % 10, unit(i % DIM), 1)));
      }
      assertEquals(0, c.manifest().segments().size(), "10 IDs never reach the limit of 100");
      assertTrue(c.search(unit(0), 1, null).size() == 1, "drained at the limit");
    }
  }

  /** "Per interval": get and delete see undrained upserts and deletes. */
  @Test
  void intervalGetAndDeleteSeeUndrainedWrites() throws IOException {
    CollectionOptions hourly =
        new CollectionOptions(1000).withDurability(Durability.INTERVAL, Duration.ofHours(1));
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, hourly)) {
      c.upsert(List.of(rec("a", unit(0), 1)));
      assertEquals(1, c.delete(List.of("a")), "an undrained upsert is live");
      assertTrue(c.get("a").isEmpty(), "an undrained delete hides the record");
      assertEquals(0, c.delete(List.of("a")));
      assertEquals(0, c.size());
    }
  }

  /**
   * A drained frame was forced, and its batch is in the records table. If such a frame is corrupt,
   * point-in-time replay must not drop it in silence: the open fails.
   */
  @Test
  void corruptDrainedFrameFailsTheOpen() throws IOException {
    CollectionOptions hourly =
        new CollectionOptions(1000).withDurability(Durability.INTERVAL, Duration.ofHours(1));
    Path crashed = dir.resolve("crashed");
    Path live = dir.resolve("live");
    try (DurableCollection c = DurableCollection.open(live, DIM, Metric.DOT, hourly)) {
      for (int i = 0; i < 20; i++) {
        c.upsert(List.of(rec(String.format("id-%02d", i), unit(i % DIM), 1)));
      }
      assertEquals(20, c.size()); // drains: every frame is forced and applied
      Files.createDirectories(crashed);
      try (Stream<Path> files = Files.list(live)) {
        for (Path f : files.toList()) {
          Files.copy(f, crashed.resolve(f.getFileName()));
        }
      }
    }
    Path wal;
    try (Stream<Path> files = Files.list(crashed)) {
      wal = files.filter(f -> f.getFileName().toString().startsWith("wal_")).findFirst().get();
    }
    byte[] bytes = Files.readAllBytes(wal);
    bytes[bytes.length / 2] ^= 0x5A;
    Files.write(wal, bytes);
    IOException e =
        assertThrows(
            IOException.class, () -> DurableCollection.open(crashed, DIM, Metric.DOT, hourly));
    assertTrue(String.valueOf(e.getMessage()).contains("forced WAL frames"), e.getMessage());
  }

  /** k times the oversample factor must not overflow. */
  @Test
  void int8SearchWithAVeryLargeK() throws IOException {
    CollectionOptions int8 = new CollectionOptions(10).withStorage(VectorStorage.INT8, 4);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, int8)) {
      for (int i = 0; i < 30; i++) {
        c.upsert(List.of(rec("id-" + i, unit(i % DIM), 1)));
      }
      assertEquals(30, c.search(unit(0), Integer.MAX_VALUE / 2, null).size());
    }
  }

  /**
   * HNSW segments (ADR-0004): compactions build graphs; unfiltered search uses them with high
   * recall and never returns a deleted or replaced version; filtered search stays exact; a reopen
   * gives the same results.
   */
  @Test
  void hnswSegmentsKeepRecallAndHideDeletedRows() throws IOException {
    CollectionOptions options =
        new CollectionOptions(300, 3).withHnsw(HnswOptions.DEFAULT.withMinRows(800));
    Random rnd = new Random(21);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    float[][] queries = new float[30][];
    for (int i = 0; i < queries.length; i++) {
      queries[i] = randomVector(rnd);
    }
    List<List<String>> before = new ArrayList<>();
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      for (int batch = 0; batch < 30; batch++) {
        List<VectorRecord> recs = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
          int id = rnd.nextInt(5000); // repeats: updates of IDs in graph segments
          recs.add(rec("id-" + id, randomVector(rnd), id % 3));
        }
        expected.upsert(recs);
        c.upsert(recs);
        List<String> gone = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
          gone.add("id-" + rnd.nextInt(5000));
        }
        assertEquals(expected.delete(gone), c.delete(gone));
      }
      int graphs = 0;
      for (SegmentEntry e : c.manifest().segments()) {
        try (dev.vectordb.storage.Segment seg =
            dev.vectordb.storage.Segment.open(
                dir.resolve(dev.vectordb.storage.Segment.fileName(e.id())), e.id())) {
          if (seg.graph() != null) {
            graphs++;
            assertTrue(e.rows() >= 800, "only large segments get a graph");
          }
        }
      }
      assertTrue(graphs > 0, "compaction built at least one graph");

      int found = 0;
      for (float[] q : queries) {
        List<Hit> want = expected.search(q, 10, null);
        List<Hit> got = c.search(q, 10, null);
        before.add(ids(got));
        assertEquals(10, got.size());
        for (Hit h : got) {
          VectorRecord live = expected.get(h.id()).orElseThrow(() -> new AssertionError(h.id()));
          float d = 0;
          for (int j = 0; j < DIM; j++) {
            d += (live.vector()[j] - q[j]) * (live.vector()[j] - q[j]);
          }
          assertEquals(-d, h.score(), 1e-3, "score of the live version of " + h.id());
        }
        Set<String> truth = Set.copyOf(ids(want));
        found += (int) got.stream().filter(h -> truth.contains(h.id())).count();
      }
      double recall = found / (10.0 * queries.length);
      assertTrue(recall >= 0.95, "recall@10 = " + recall);
    }
    // Filtered search: EXACT equals brute force; the graph strategies return only matching live
    // rows, with high recall (ADR-0004 decision 6).
    java.util.function.Predicate<Map<String, Object>> f =
        m -> Integer.valueOf(1).equals(m.get("group"));
    for (FilterStrategy strategy : FilterStrategy.values()) {
      CollectionOptions o = options.withHnsw(options.hnsw().withFilterStrategy(strategy));
      try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, o)) {
        int found = 0;
        for (float[] q : queries) {
          List<String> want = ids(expected.search(q, 10, f));
          List<Hit> got = c.search(q, 10, f);
          if (strategy == FilterStrategy.EXACT) {
            assertEquals(want, ids(got), "EXACT equals brute force");
          }
          for (Hit h : got) {
            assertEquals(1, h.metadata().get("group"), strategy + " returned a non-matching row");
          }
          found += (int) got.stream().filter(h -> want.contains(h.id())).count();
        }
        double recall = found / (10.0 * queries.length);
        assertTrue(recall >= 0.9, strategy + " filtered recall@10 = " + recall);
      }
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      for (int i = 0; i < queries.length; i++) {
        assertEquals(before.get(i), ids(c.search(queries[i], 10, null)), "same after reopen");
      }
    }
  }

  /**
   * Keyword search (ADR-0006) covers memtable and flushed records and applies the filter. Text and
   * metadata commit together: after a crash between the WAL force and the records-table write, the
   * replay restores both, and keyword search finds the text.
   */
  @Test
  void keywordSearchSurvivesFlushCrashAndReopen() throws IOException {
    CollectionOptions options = new CollectionOptions(4);
    boolean[] armed = {false};
    DurableCollection.FaultInjector crash =
        p -> {
          if (p == CrashPoint.AFTER_WAL_SYNC && armed[0]) {
            armed[0] = false;
            throw new IOException("simulated crash at " + p);
          }
        };
    DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options, crash);
    try {
      for (int i = 0; i < 6; i++) { // more than the memtable limit: some flush
        c.upsert(
            List.of(
                new VectorRecord(
                    "doc-" + i, unit(i), Map.of("group", i % 2), "shared word number" + i)));
      }
      assertTrue(c.manifest().segments().size() > 0, "flushed");
      assertEquals(6, c.searchKeyword("shared", 10, null).size());
      assertEquals(
          List.of("doc-1", "doc-3", "doc-5"),
          ids(c.searchKeyword("shared", 10, m -> Integer.valueOf(1).equals(m.get("group"))))
              .stream()
              .sorted()
              .toList());
      armed[0] = true;
      assertThrows(
          IOException.class,
          () -> c.upsert(List.of(new VectorRecord("late", unit(0), Map.of("v", 7), "zebra"))));
    } finally {
      c.close();
    }
    try (DurableCollection r = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      List<Hit> late = r.searchKeyword("ZEBRA", 10, null);
      assertEquals(List.of("late"), ids(late));
      assertEquals(Map.of("v", 7), late.get(0).metadata(), "metadata with the text");
      r.delete(List.of("doc-0"));
      assertEquals(5, r.searchKeyword("shared", 10, null).size());
    }
  }

  /** Hybrid search fuses both lists: a keyword-only match still appears; a match in both wins. */
  @Test
  void hybridSearchFusesVectorAndKeywordLists() throws IOException {
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.DOT, new CollectionOptions(100))) {
      c.upsert(
          List.of(
              new VectorRecord("both", unit(0), Map.of(), "invoice number A-17"),
              new VectorRecord("vector-only", unit(0), Map.of(), "unrelated words"),
              new VectorRecord("keyword-only", unit(5), Map.of(), "invoice archive"),
              new VectorRecord("neither", unit(9), Map.of(), "nothing here")));
      List<Hit> hits = c.searchHybrid(unit(0), "invoice A-17", 3, null);
      assertEquals("both", hits.get(0).id());
      assertTrue(ids(hits).contains("keyword-only"), "keyword-only match: " + ids(hits));
      assertTrue(ids(hits).contains("vector-only"), "vector-only match: " + ids(hits));
      FusionOptions vectorOnly = FusionOptions.DEFAULT.withWeights(1, 0);
      assertEquals(
          ids(c.search(unit(0), 3, null)),
          ids(c.searchHybrid(unit(0), "invoice", 3, null, vectorOnly)));
      assertThrows(
          IllegalArgumentException.class,
          () -> c.searchHybrid(unit(0), "x", 5, null, FusionOptions.DEFAULT.withCandidateK(4)));
      assertThrows(IllegalArgumentException.class, () -> FusionOptions.DEFAULT.withWeights(-1, 1));
    }
  }

  /**
   * Regression: each open starts a new, empty WAL file. With unflushed writes, recovery kept that
   * empty file, so the third open in a row tried to create the same file name again.
   */
  @Test
  void manyOpensWithoutWritesKeepUnflushedData() throws IOException {
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.DOT, new CollectionOptions(100))) {
      c.upsert(List.of(rec("a", unit(0), 1)));
    }
    for (int i = 0; i < 4; i++) {
      try (DurableCollection c =
          DurableCollection.open(dir, DIM, Metric.DOT, new CollectionOptions(100))) {
        assertTrue(c.get("a").isPresent(), "open " + i);
      }
    }
    assertEquals(
        2,
        dataFiles().stream().filter(f -> f.startsWith("wal_")).count(),
        "the data and a new WAL");
  }

  private Set<String> dataFiles() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files
          .map(p -> p.getFileName().toString())
          .filter(n -> !n.startsWith("collection.db-")) // SQLite's own -wal and -shm files
          .collect(java.util.stream.Collectors.toSet());
    }
  }

  @Test
  void openExistingUsesTheStoredSettings() throws IOException {
    CollectionOptions int8 =
        new CollectionOptions(100)
            .withStorage(VectorStorage.INT8, CollectionOptions.DEFAULT_OVERSAMPLE);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, int8)) {
      c.upsert(List.of(new VectorRecord("a", unit(1))));
    }
    try (DurableCollection c = DurableCollection.openExisting(dir, new CollectionOptions(100))) {
      assertEquals(DIM, c.dim());
      assertEquals(Metric.L2, c.metric());
      assertEquals(VectorStorage.INT8, c.options().storage());
      assertTrue(c.get("a").isPresent());
    }
  }

  @Test
  void openExistingRefusesADirectoryWithoutACollection() throws IOException {
    Path empty = Files.createDirectories(dir.resolve("empty"));
    assertThrows(
        NoSuchFileException.class,
        () -> DurableCollection.openExisting(empty, CollectionOptions.defaults()));
    assertFalse(Files.exists(empty.resolve(DurableCollection.DB_FILE)), "nothing is created");
  }
}

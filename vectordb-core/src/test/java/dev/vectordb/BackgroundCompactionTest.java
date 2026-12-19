package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vectordb.DurableCollection.CrashPoint;
import dev.vectordb.DurableCollection.FaultInjector;
import dev.vectordb.storage.Manifest.SegmentEntry;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Background compactions (ADR-0001 decision 10): a merge runs without the writer lock, and the
 * deletes and updates made while it runs are carried into the new segment at its commit.
 */
class BackgroundCompactionTest {

  private static final int DIM = 8;
  private static final long TIMEOUT_S = 30;

  @TempDir Path dir;

  /** Pauses the first background merge after its file is written, until the test lets it go. */
  private static final class PausedMerge implements FaultInjector {
    final CountDownLatch reached = new CountDownLatch(1);
    final CountDownLatch proceed = new CountDownLatch(1);

    @Override
    public void at(CrashPoint point) throws IOException {
      if (point == CrashPoint.AFTER_MERGE_RUN && reached.getCount() > 0) {
        reached.countDown();
        try {
          if (!proceed.await(TIMEOUT_S, TimeUnit.SECONDS)) {
            throw new IOException("the test did not release the merge");
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
      }
    }

    void awaitPause() throws InterruptedException {
      assertTrue(reached.await(TIMEOUT_S, TimeUnit.SECONDS), "a background merge started");
    }
  }

  private static float[] vector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  /** Three batches of 10 records; with a memtable of 10 IDs, each flushes one segment. */
  private static void writeThreeSegments(DurableCollection c) throws IOException {
    Random rnd = new Random(7);
    for (int b = 0; b < 3; b++) {
      List<VectorRecord> batch = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        batch.add(new VectorRecord("s" + b + "-" + i, vector(rnd), Map.of("v", 1)));
      }
      c.upsert(batch);
    }
  }

  private static void assertVisibleState(DurableCollection c) throws IOException {
    assertTrue(c.get("s0-1").isEmpty(), "deleted and flushed during the merge");
    assertTrue(c.get("s2-3").isEmpty(), "deleted during the merge, not flushed");
    assertEquals(2, c.get("s1-2").orElseThrow().metadata().get("v"), "updated during the merge");
    assertEquals(28, c.size());
    List<Hit> all = c.search(new float[DIM], 100, null);
    Set<String> ids = new HashSet<>();
    for (Hit h : all) {
      assertTrue(ids.add(h.id()), "no record is returned twice: " + h.id());
    }
    assertEquals(28, ids.size());
    assertFalse(ids.contains("s0-1") || ids.contains("s2-3"));
  }

  @Test
  void deletesAndUpdatesDuringAMergeAreCarriedIntoTheNewSegment() throws Exception {
    carriesDeletesAndUpdates(new CollectionOptions(10, 3)); // background compaction
  }

  /**
   * The same with IVF lists on the merged segment: the IVF build puts the rows in list order, so
   * the carried deletes and the record locations must follow the new rows (ADR-0004 decision 9).
   */
  @Test
  void carriedDeletesFollowTheRowsOfAnIvfSegment() throws Exception {
    carriesDeletesAndUpdates(
        new CollectionOptions(10, 3)
            .withIndex(IndexKind.IVF)
            .withIvf(IvfOptions.DEFAULT.withMinRows(20)));
  }

  private void carriesDeletesAndUpdates(CollectionOptions options) throws Exception {
    PausedMerge pause = new PausedMerge();
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options, pause)) {
      writeThreeSegments(c);
      pause.awaitPause(); // the merge of the three segments has written its file

      // The writer lock is free: these calls do not wait for the merge.
      c.delete(List.of("s0-1"));
      c.upsert(List.of(new VectorRecord("s1-2", vector(new Random(9)), Map.of("v", 2))));
      c.flush(); // writes deleted rows for segments 1 and 2, and a segment for the update
      c.delete(List.of("s2-3")); // a pending tombstone only

      pause.proceed.countDown();
      c.awaitMerges();
      SegmentEntry merged =
          c.manifest().segments().stream().filter(e -> e.rows() == 30).findFirst().orElseThrow();
      assertEquals(1, merged.deleteGeneration(), "the carried deletes are generation 1");
      assertEquals(2, merged.deletedRows(), "s0-1 and the old version of s1-2");
      assertVisibleState(c);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertVisibleState(c);
    }
  }

  /**
   * Regression: a record deleted, flushed (so its records-table row is purged), and written again
   * during a merge has no location; the merge commit must not bind it to its copied old row, which
   * the commit marks deleted. Found by the stress test in a Linux container.
   */
  @Test
  void aRecordWrittenAgainDuringAMergeKeepsItsOwnLocation() throws Exception {
    PausedMerge pause = new PausedMerge();
    CollectionOptions options = new CollectionOptions(10, 3);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options, pause)) {
      writeThreeSegments(c);
      pause.awaitPause();
      c.delete(List.of("s0-4"));
      c.flush(); // the old row of s0-4 is deleted, and its records-table row purged
      c.upsert(List.of(new VectorRecord("s0-4", vector(new Random(11)), Map.of("v", 3))));
      pause.proceed.countDown();
      c.awaitMerges();

      assertTrue(
          c.storedRecord("s0-4").orElseThrow().location() == null,
          "the new version is only in the memtable");
      assertEquals(3, c.get("s0-4").orElseThrow().metadata().get("v"));
      assertEquals(30, c.size());
      c.flush();
      c.compact();
      assertEquals(30, c.size());
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertEquals(30, c.size());
      assertEquals(3, c.get("s0-4").orElseThrow().metadata().get("v"));
    }
  }

  /**
   * A flush writes no graph; the merge thread rewrites a plain segment of at least {@code minRows}
   * live rows with its graph (ADR-0004 decision 2), and search finds the same records.
   */
  @Test
  void theMergeThreadAddsAGraphToAFlushedSegment() throws Exception {
    CollectionOptions options =
        new CollectionOptions(100, 8).withHnsw(HnswOptions.DEFAULT.withMinRows(50));
    Random rnd = new Random(13);
    List<VectorRecord> records = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      records.add(new VectorRecord("r" + i, vector(rnd), Map.of()));
    }
    float[] query = vector(rnd);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      c.upsert(records); // 100 IDs: the memtable flushes one segment without a graph
      List<String> before = ids(c.search(query, 5, null));
      c.awaitMerges();
      List<SegmentEntry> segments = c.manifest().segments();
      assertEquals(1, segments.size());
      long id = segments.getFirst().id();
      assertTrue(id > 1, "the flushed segment 1 was rewritten as segment " + id);
      try (Segment seg = Segment.open(dir.resolve(Segment.fileName(id)), id)) {
        assertTrue(seg.graph() != null, "the rewritten segment has a graph");
      }
      assertEquals(before, ids(c.search(query, 5, null)), "the graph finds the same top 5");
    }
  }

  private static List<String> ids(List<Hit> hits) {
    return hits.stream().map(Hit::id).toList();
  }

  @Test
  void closeDuringAMergeDoesNotCommitIt() throws Exception {
    PausedMerge pause = new PausedMerge();
    DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(10, 3), pause);
    writeThreeSegments(c);
    pause.awaitPause();
    Thread closer =
        Thread.ofPlatform()
            .start(() -> {
              try {
                c.close();
              } catch (IOException e) {
                throw new IllegalStateException(e);
              }
            });
    // close() sets its stop flag, then waits with a timeout for the merge thread. Release the
    // merge only when close() waits, so the merge sees the flag and does not commit.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S);
    while (closer.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    pause.proceed.countDown();
    closer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_S));
    assertFalse(closer.isAlive(), "close returned");

    try (DurableCollection reopened =
        DurableCollection.open(
            dir, DIM, Metric.L2, new CollectionOptions(10, 3).withCompaction(Compaction.INLINE))) {
      assertEquals(30, reopened.size());
      assertEquals(3, reopened.manifest().segments().size(), "the merge did not commit");
      assertEquals(reopened.manifest().fileNames(), segmentFiles(), "no file is left over");
    }
  }

  @Test
  void aFailedBackgroundMergeLosesNoData() throws Exception {
    FaultInjector crash =
        p -> {
          if (p == CrashPoint.AFTER_MERGE_RUN) {
            throw new IOException("injected crash at " + p);
          }
        };
    DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, new CollectionOptions(10, 3), crash);
    writeThreeSegments(c);
    c.awaitMerges();
    assertThrows(IllegalStateException.class, c::size, "the failure is reported to the caller");
    c.close();
    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.L2)) {
      assertEquals(30, reopened.size());
      reopened.compact();
      assertEquals(30, reopened.size());
    }
  }

  private Set<String> segmentFiles() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      Set<String> names = new HashSet<>();
      files
          .map(p -> p.getFileName().toString())
          .filter(n -> n.startsWith("seg_"))
          .forEach(names::add);
      return names;
    }
  }
}

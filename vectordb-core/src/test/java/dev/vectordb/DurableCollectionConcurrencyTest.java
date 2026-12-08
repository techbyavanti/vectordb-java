package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Plan item 12: searches during writes, flushes, and compactions (ADR-0001 decision 9). */
class DurableCollectionConcurrencyTest {

  @TempDir Path dir;

  private static final int DIM = 16;
  private static final int IDS = 300;

  /** The vector of an ID never changes; updates change only its metadata. */
  private static float[] vectorOf(int id) {
    Random rnd = new Random(1000L + id);
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static float[] unit0() {
    float[] v = new float[DIM];
    v[0] = 1f;
    return v;
  }

  /**
   * One writer upserts, updates, and deletes, which causes many flushes and compactions. Four
   * readers search all the time. Each ID has one fixed vector, so a query with that vector puts
   * every visible version of the ID at the top: a stale version would show as a duplicate. An
   * anchor record that never changes must always be the best hit for its own vector.
   */
  @Test
  void searchesStayCorrectDuringWritesFlushesAndCompactions() throws Exception {
    CollectionOptions options = new CollectionOptions(40, 3);
    ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
    AtomicBoolean done = new AtomicBoolean();
    AtomicLong searches = new AtomicLong();
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.COSINE, options)) {
      c.upsert(List.of(new VectorRecord("anchor", unit0(), Map.of("v", 0))));

      List<Thread> readers = new ArrayList<>();
      for (int t = 0; t < 4; t++) {
        long seed = t;
        readers.add(
            Thread.ofPlatform()
                .start(() -> {
                  Random rnd = new Random(seed);
                  try {
                    while (!done.get()) {
                      checkOneSearch(c, rnd);
                      searches.incrementAndGet();
                    }
                  } catch (Throwable e) {
                    errors.add(e);
                  }
                }));
      }

      Random rnd = new Random(99);
      for (int round = 0; round < 150; round++) {
        List<VectorRecord> batch = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
          int id = rnd.nextInt(IDS);
          batch.add(new VectorRecord("id-" + id, vectorOf(id), Map.of("v", round)));
        }
        c.upsert(batch);
        c.delete(List.of("id-" + rnd.nextInt(IDS)));
      }
      done.set(true);
      for (Thread r : readers) {
        r.join();
      }
      assertTrue(errors.isEmpty(), () -> "reader failed: " + errors.peek());
      assertTrue(searches.get() > 100, "readers ran: " + searches.get());
      assertTrue(c.manifest().generation() > 20, "many flushes and compactions committed");
    }
  }

  private static void checkOneSearch(DurableCollection c, Random rnd) throws IOException {
    List<Hit> anchor = c.search(unit0(), 1, null);
    assertEquals("anchor", anchor.get(0).id());
    assertEquals(1f, anchor.get(0).score(), 1e-5);

    int id = rnd.nextInt(IDS);
    List<Hit> hits = c.search(vectorOf(id), 5, null);
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < hits.size(); i++) {
      assertTrue(seen.add(hits.get(i).id()), "duplicate (stale version) of " + hits.get(i).id());
      if (i > 0) {
        assertTrue(hits.get(i - 1).score() >= hits.get(i).score(), "sorted best first");
      }
    }
    if (hits.get(0).id().equals("id-" + id)) {
      assertEquals(1f, hits.get(0).score(), 1e-5);
    }
  }

  /** Plan acceptance: no file is deleted while a snapshot uses it. */
  @Test
  void noSegmentFileIsDeletedWhileASnapshotUsesIt() throws IOException {
    try (DurableCollection c =
        DurableCollection.open(
            dir, DIM, Metric.DOT, new CollectionOptions(10, 3).withCompaction(Compaction.INLINE))) {
      for (int s = 0; s < 2; s++) {
        c.upsert(batch(s)); // segments 1 and 2
      }
      DurableCollection.Pin pin = c.pinSnapshot(); // a long search on segments 1 and 2
      c.upsert(batch(2)); // segment 3, then a merge of 1, 2, and 3 into segment 4
      assertEquals(List.of(4L), c.manifest().segments().stream().map(e -> e.id()).toList());
      assertTrue(Files.exists(dir.resolve("seg_1.seg")), "pinned: still on disk");
      assertTrue(Files.exists(dir.resolve("seg_2.seg")), "pinned: still on disk");
      assertFalse(Files.exists(dir.resolve("seg_3.seg")), "not pinned: deleted at once");
      assertEquals(30, c.search(vectorOf(0), 100, null).size(), "new searches see segment 4");

      pin.close(); // the search ends
      assertFalse(Files.exists(dir.resolve("seg_1.seg")));
      assertFalse(Files.exists(dir.resolve("seg_2.seg")));
      assertTrue(Files.exists(dir.resolve("seg_4.seg")));
    }
  }

  /** A close while a search runs keeps the search's segments mapped until it ends. */
  @Test
  void closeWaitsForPinnedSegmentsAndKeepsTheirFiles() throws IOException {
    DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.DOT, new CollectionOptions(10, 3));
    c.upsert(batch(0));
    DurableCollection.Pin pin = c.pinSnapshot();
    c.close();
    pin.close(); // the last reference: unmaps segment 1, but does not delete it
    assertTrue(Files.exists(dir.resolve("seg_1.seg")));
    try (DurableCollection reopened = DurableCollection.open(dir, DIM, Metric.DOT)) {
      assertEquals(10, reopened.size());
    }
  }

  private static List<VectorRecord> batch(int s) {
    List<VectorRecord> recs = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      int id = s * 10 + i;
      recs.add(new VectorRecord("id-" + id, vectorOf(id), Map.of("v", 0)));
    }
    return recs;
  }

  /**
   * Keyword searches run on read-only connections, in parallel with each other and with writes
   * (ADR-0006). An anchor record that never changes is always the only match for its rare term;
   * after close, a keyword search fails as any other call does.
   */
  @Test
  void keywordSearchesRunDuringWrites() throws Exception {
    ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
    AtomicBoolean done = new AtomicBoolean();
    AtomicLong searches = new AtomicLong();
    DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.COSINE, new CollectionOptions(50, 3));
    try (c) {
      c.upsert(List.of(new VectorRecord("anchor", unit0(), Map.of(), "zebra anchor")));
      List<Thread> readers = new ArrayList<>();
      for (int t = 0; t < 4; t++) {
        readers.add(
            Thread.ofPlatform()
                .start(() -> {
                  try {
                    while (!done.get()) {
                      List<Hit> hits = c.searchKeyword("zebra", 5, null);
                      assertEquals(List.of("anchor"), hits.stream().map(Hit::id).toList());
                      searches.incrementAndGet();
                    }
                  } catch (Throwable e) {
                    errors.add(e);
                  }
                }));
      }
      for (int i = 0; i < 400; i++) {
        c.upsert(
            List.of(new VectorRecord("r" + (i % 120), vectorOf(i % 120), Map.of(), "horse " + i)));
      }
      done.set(true);
      for (Thread r : readers) {
        r.join();
      }
      assertTrue(errors.isEmpty(), () -> "reader failed: " + errors.peek());
      assertTrue(searches.get() > 0);
      assertEquals(120, c.searchKeyword("horse", 500, null).size());
    }
    assertThrows(IllegalStateException.class, () -> c.searchKeyword("zebra", 5, null));
  }
}

package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Collections with IVF lists (plan Phase 7 item 2, ADR-0004 decision 9). The oracle is the
 * in-memory brute-force collection with the same records.
 */
class DurableCollectionIvfTest {

  private static final int DIM = 8;
  private static final int ALL_LISTS = Integer.MAX_VALUE;

  @TempDir Path dir;

  private static float[] randomVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static CollectionOptions ivf(int nprobe) {
    return new CollectionOptions(500, 3)
        .withCompaction(Compaction.INLINE)
        .withIndex(IndexKind.IVF)
        .withIvf(new IvfOptions(nprobe, 400))
        .withIndexedFields(Set.of("group"));
  }

  /** Writes records over many flushes and merges, with updates and deletes, into both. */
  private static void write(DurableCollection c, VectorCollection expected, Random rnd, int count)
      throws IOException {
    for (int start = 0; start < count; start += 250) {
      List<VectorRecord> batch = new ArrayList<>();
      for (int i = start; i < start + 250; i++) {
        int group = rnd.nextInt(100);
        batch.add(
            new VectorRecord(
                "id-" + rnd.nextInt(count), randomVector(rnd), Map.of("group", group)));
      }
      c.upsert(batch);
      expected.upsert(batch);
      List<String> gone = List.of("id-" + rnd.nextInt(count), "id-" + rnd.nextInt(count));
      c.delete(gone);
      expected.delete(gone);
    }
  }

  private static List<String> ids(List<Hit> hits) {
    return hits.stream().map(Hit::id).toList();
  }

  @Test
  void readingEveryListMatchesBruteForceForEachMetric() throws IOException {
    for (Metric metric : Metric.values()) {
      Path d = dir.resolve(metric.name());
      Random rnd = new Random(91);
      VectorCollection expected = new VectorCollection(DIM, metric);
      try (DurableCollection c = DurableCollection.open(d, DIM, metric, ivf(ALL_LISTS))) {
        write(c, expected, rnd, 5_000);
        for (int q = 0; q < 30; q++) {
          float[] query = randomVector(rnd);
          assertEquals(
              ids(expected.search(query, 10, null)),
              ids(c.search(query, 10, null)),
              metric + " query " + q);
        }
      }
    }
  }

  @Test
  void filtersMatchBruteForceWhenEveryListIsRead() throws IOException {
    Random rnd = new Random(92);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    List<Predicate<Map<String, Object>>> filters =
        List.of(
            Filters.equal("group", 7),
            Filters.lessThan("group", 30),
            Filters.atLeast("group", 10),
            m -> ((Number) Objects.requireNonNull(m.get("group"))).intValue() % 3 == 0);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, ivf(ALL_LISTS))) {
      write(c, expected, rnd, 5_000);
      for (Predicate<Map<String, Object>> f : filters) {
        for (int q = 0; q < 10; q++) {
          float[] query = randomVector(rnd);
          assertEquals(
              ids(expected.search(query, 10, f)), ids(c.search(query, 10, f)), f.toString());
        }
      }
    }
  }

  @Test
  void recordsKeepTheirVectorsAfterTheRowsAreReordered() throws IOException {
    Random rnd = new Random(93);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, ivf(4))) {
      write(c, expected, rnd, 3_000);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, ivf(4))) {
      for (int i = 0; i < 3_000; i++) {
        String id = "id-" + i;
        assertEquals(expected.get(id).isPresent(), c.get(id).isPresent(), id);
        if (expected.get(id).isPresent()) {
          VectorRecord want = expected.get(id).orElseThrow();
          VectorRecord got = c.get(id).orElseThrow();
          assertArrayEquals(want.vector(), got.vector(), id);
          assertEquals(want.metadata(), got.metadata(), id);
        }
      }
      assertEquals(expected.size(), c.size());
    }
  }

  @Test
  void aFewListsKeepMostOfTheRecall() throws IOException {
    Random rnd = new Random(94);
    VectorCollection expected = new VectorCollection(DIM, Metric.COSINE);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.COSINE, ivf(16))) {
      write(c, expected, rnd, 10_000);
      int found = 0;
      int total = 0;
      for (int q = 0; q < 50; q++) {
        float[] query = randomVector(rnd);
        Set<String> want = new HashSet<>(ids(expected.search(query, 10, null)));
        for (String id : ids(c.search(query, 10, null))) {
          if (want.contains(id)) {
            found++;
          }
        }
        total += want.size();
      }
      double recall = (double) found / total;
      assertTrue(recall >= 0.8, "recall " + recall);
    }
  }

  @Test
  void theListCountIsTheRoundedSquareRoot() {
    assertEquals(1, IvfOptions.lists(0));
    assertEquals(1, IvfOptions.lists(1));
    assertEquals(71, IvfOptions.lists(5_000));
    assertEquals(1_000, IvfOptions.lists(1_000_000));
  }

  @Test
  void bestListsAreTheHighestScoresInOrder() {
    float[] scores = {0.1f, 0.9f, 0.5f, 0.9f, -1f};
    assertArrayEquals(new int[] {1, 3, 2}, SegmentSearch.bestLists(scores, 3));
    assertArrayEquals(new int[] {1, 3, 2, 0, 4}, SegmentSearch.bestLists(scores, 5));
  }
}

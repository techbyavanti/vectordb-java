package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Filtered search with indexed metadata fields (plan Phase 6 item 2, ADR-0004 decision 7). The
 * oracle is the in-memory brute-force collection with the same records.
 */
class DurableCollectionIndexTest {

  private static final int DIM = 8;
  private static final Set<String> FIELDS = Set.of("group", "tag", "flag");

  @TempDir Path dir;

  private static float[] randomVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static VectorRecord rec(String id, Random rnd) {
    int group = rnd.nextInt(100);
    return new VectorRecord(
        id,
        randomVector(rnd),
        Map.of("group", group, "tag", "t" + group % 7, "flag", group % 2 == 0, "other", group));
  }

  /**
   * Filters from 1% to 90% selectivity, with and, or, in, and a clause on a field without index.
   */
  private static List<Predicate<Map<String, Object>>> filters() {
    return List.of(
        Filters.equal("group", 42),
        Filters.lessThan("group", 10),
        Filters.atMost("group", 49),
        Filters.lessThan("group", 90),
        Filters.in("tag", List.of("t1", "t3")),
        Filters.equal("flag", true),
        Filters.and(List.of(Filters.equal("flag", false), Filters.greaterThan("group", 80))),
        Filters.or(List.of(Filters.equal("group", 3), Filters.equal("tag", "t5"))),
        Filters.and(List.of(Filters.lessThan("group", 30), Filters.equal("other", 7))),
        Filters.or(List.of(Filters.equal("group", 3), Filters.equal("other", 5))));
  }

  /** Writes records over many flushes, with updates and deletes, into both collections. */
  private static void write(DurableCollection c, VectorCollection expected, Random rnd, int count)
      throws IOException {
    for (int start = 0; start < count; start += 200) {
      List<VectorRecord> batch = new ArrayList<>();
      for (int i = start; i < start + 200; i++) {
        batch.add(rec("id-" + rnd.nextInt(count), rnd));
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
  void exactScansWithTheIndexMatchBruteForce() throws IOException {
    Random rnd = new Random(81);
    CollectionOptions options =
        new CollectionOptions(500, 3)
            .withCompaction(Compaction.INLINE)
            .withHnsw(HnswOptions.OFF)
            .withIndexedFields(FIELDS);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      write(c, expected, rnd, 4_000);
      for (Predicate<Map<String, Object>> f : filters()) {
        for (int q = 0; q < 10; q++) {
          float[] query = randomVector(rnd);
          assertEquals(
              ids(expected.search(query, 10, f)), ids(c.search(query, 10, f)), f.toString());
        }
      }
    }
  }

  @Test
  void graphSearchWithTheIndexKeepsRecall() throws IOException {
    Random rnd = new Random(82);
    CollectionOptions options =
        new CollectionOptions(2_000, 3)
            .withHnsw(HnswOptions.DEFAULT.withMinRows(1_000))
            .withIndexedFields(FIELDS);
    VectorCollection expected = new VectorCollection(DIM, Metric.COSINE);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.COSINE, options)) {
      write(c, expected, rnd, 12_000);
      c.flush();
      for (Predicate<Map<String, Object>> f : filters()) {
        int found = 0;
        int total = 0;
        for (int q = 0; q < 20; q++) {
          float[] query = randomVector(rnd);
          Set<String> want = new HashSet<>(ids(expected.search(query, 10, f)));
          for (String id : ids(c.search(query, 10, f))) {
            if (want.contains(id)) {
              found++;
            }
          }
          total += want.size();
        }
        double recall = (double) found / total;
        assertTrue(recall >= 0.95, "recall " + recall + " for " + f);
      }
    }
  }

  @Test
  void indexedFieldsAreStoredAndFixed() throws IOException {
    CollectionOptions options = CollectionOptions.defaults().withIndexedFields(FIELDS);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, options)) {
      c.upsert(List.of(rec("a", new Random(83))));
    }
    try (DurableCollection c = DurableCollection.openExisting(dir, CollectionOptions.defaults())) {
      assertEquals(FIELDS, c.options().indexedFields());
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> DurableCollection.open(dir, DIM, Metric.L2, CollectionOptions.defaults()));
  }

  @Test
  void fieldNamesMustBeOneLine() {
    assertThrows(
        IllegalArgumentException.class,
        () -> CollectionOptions.defaults().withIndexedFields(Set.of("a\nb")));
    assertThrows(
        IllegalArgumentException.class,
        () -> CollectionOptions.defaults().withIndexedFields(Set.of("")));
  }
}

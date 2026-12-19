package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Collections with product-quantization codes (plan Phase 7 item 3, ADR-0005 decision 8). The
 * oracle is the in-memory brute-force collection with the same records.
 */
class DurableCollectionPqTest {

  private static final int DIM = 16;

  @TempDir Path dir;

  private static float[] randomVector(Random rnd) {
    float[] v = new float[DIM];
    for (int j = 0; j < DIM; j++) {
      v[j] = (float) rnd.nextGaussian();
    }
    return v;
  }

  private static CollectionOptions pq(int oversample) {
    return new CollectionOptions(500, 3)
        .withCompaction(Compaction.INLINE)
        .withStorage(VectorStorage.PQ, oversample)
        .withHnsw(HnswOptions.OFF);
  }

  private static void write(DurableCollection c, VectorCollection expected, Random rnd, int count)
      throws IOException {
    for (int start = 0; start < count; start += 250) {
      List<VectorRecord> batch = new ArrayList<>();
      for (int i = start; i < start + 250; i++) {
        batch.add(new VectorRecord("id-" + rnd.nextInt(count), randomVector(rnd), Map.of()));
      }
      c.upsert(batch);
      expected.upsert(batch);
      List<String> gone = List.of("id-" + rnd.nextInt(count));
      c.delete(gone);
      expected.delete(gone);
    }
  }

  private static double recall(
      DurableCollection c, VectorCollection expected, Random rnd, int queries) throws IOException {
    int found = 0;
    int total = 0;
    for (int q = 0; q < queries; q++) {
      float[] query = randomVector(rnd);
      Set<String> want = new HashSet<>();
      for (Hit h : expected.search(query, 10, null)) {
        want.add(h.id());
      }
      for (Hit h : c.search(query, 10, null)) {
        if (want.contains(h.id())) {
          found++;
        }
      }
      total += want.size();
    }
    return (double) found / total;
  }

  @Test
  void aRerankOfEveryRowMatchesBruteForce() throws IOException {
    for (Metric metric : Metric.values()) {
      Random rnd = new Random(31);
      VectorCollection expected = new VectorCollection(DIM, metric);
      Path d = dir.resolve(metric.name());
      // An oversample large enough to rerank every row gives exact float32 results.
      try (DurableCollection c = DurableCollection.open(d, DIM, metric, pq(10_000))) {
        write(c, expected, rnd, 3_000);
        for (int q = 0; q < 20; q++) {
          float[] query = randomVector(rnd);
          List<String> want = expected.search(query, 10, null).stream().map(Hit::id).toList();
          List<String> got = c.search(query, 10, null).stream().map(Hit::id).toList();
          assertEquals(want, got, metric + " query " + q);
        }
      }
    }
  }

  @Test
  void theDefaultRerankKeepsMostOfTheRecall() throws IOException {
    Random rnd = new Random(32);
    VectorCollection expected = new VectorCollection(DIM, Metric.L2);
    try (DurableCollection c =
        DurableCollection.open(dir, DIM, Metric.L2, pq(CollectionOptions.DEFAULT_OVERSAMPLE))) {
      write(c, expected, rnd, 6_000);
      double withRerank = recall(c, expected, rnd, 50);
      assertTrue(withRerank >= 0.8, "recall with rerank " + withRerank);
    }
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.L2, pq(0))) {
      double codesOnly = recall(c, expected, new Random(33), 50);
      assertTrue(codesOnly < 1.0, "PQ scores alone are approximate: " + codesOnly);
    }
  }

  @Test
  void theMergeThreadWritesPqCodes() throws IOException {
    Random rnd = new Random(34);
    VectorCollection expected = new VectorCollection(DIM, Metric.DOT);
    CollectionOptions options = pq(4).withCompaction(Compaction.BACKGROUND);
    try (DurableCollection c = DurableCollection.open(dir, DIM, Metric.DOT, options)) {
      write(c, expected, rnd, 2_000);
      c.flush();
      c.compact();
      int coded = 0;
      for (Path f : segmentFiles()) {
        String n = f.getFileName().toString();
        long id = Long.parseLong(n.substring(4, n.length() - 4));
        try (Segment s = Segment.open(f, id)) {
          if (s.hasPqCodes()) {
            coded++;
          }
        }
      }
      assertTrue(coded > 0, "the merge thread wrote PQ codes");
    }
  }

  private List<Path> segmentFiles() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files.filter(p -> p.getFileName().toString().endsWith(".seg")).toList();
    }
  }
}

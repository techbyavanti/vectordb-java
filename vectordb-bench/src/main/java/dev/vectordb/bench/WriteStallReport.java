package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.Compaction;
import dev.vectordb.DurableCollection;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Report;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Write stalls from compactions (plan Phase 4 item 1, ADR-0001 decision 10): the latency of each
 * upsert batch while a dataset is written, with compactions inline (under the writer lock) and in
 * the background, in the same run (lesson L20). Recall is measured on both results.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.WriteStallReport --datasets sift-128-euclidean
 * </pre>
 *
 * <p>A command-line program; it runs on one thread (plus the merge thread of the collection).
 */
public final class WriteStallReport {

  private static final int BATCH = 1000;

  private WriteStallReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    String name = opt.getOrDefault("datasets", BenchData.SYNTHETIC);
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int k = 10;
    int ef = Integer.parseInt(opt.getOrDefault("ef", "80"));
    Path work = Path.of(opt.getOrDefault("work", "target/write-stall-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Write stalls: compactions inline and in the background")
            .param("dataset", name)
            .param("batch", BATCH)
            .param("memtable limit", CollectionOptions.defaults().memtableLimit())
            .param(
                "HNSW",
                "M "
                    + HnswOptions.DEFAULT.m()
                    + ", efConstruction "
                    + HnswOptions.DEFAULT.efConstruction()
                    + ", minRows "
                    + HnswOptions.DEFAULT.minRows())
            .param("efSearch for recall", ef)
            .note(
                "upsert ms: the time of each upsert call of 1,000 records. A flush, and with"
                    + " INLINE the compactions and graph builds it makes due, run inside that call.")
            .note(
                "write s: until the last upsert returns. total s: also the final flush and"
                    + " compact(), which waits for background merges, so both modes end with the"
                    + " same kind of layout.");

    System.err.println("dataset " + name + ": loading");
    AnnDataset d = BenchData.load(data, name, limit, queries);
    int[][] truth = d.groundTruth();
    if (truth == null) {
      truth = BenchData.bruteForce(d, k);
    }
    for (Compaction mode : Compaction.values()) {
      Path dir = work.resolve(name + "-" + mode);
      BenchCli.deleteTree(dir);
      CollectionOptions o = CollectionOptions.defaults().withCompaction(mode);
      FloatMatrix m = d.base();
      double[] lat = new double[(m.rows() + BATCH - 1) / BATCH];
      int batches = 0;
      long t0 = System.nanoTime();
      double writeS;
      try (DurableCollection c =
          DurableCollection.open(dir, m.dim(), Metric.parse(d.metric()), o)) {
        List<VectorRecord> batch = new ArrayList<>(BATCH);
        for (int i = 0; i < m.rows(); i++) {
          batch.add(new VectorRecord(Integer.toString(i), m.row(i)));
          if (batch.size() == BATCH || i == m.rows() - 1) {
            long s = System.nanoTime();
            c.upsert(batch);
            lat[batches++] = (System.nanoTime() - s) / 1e6;
            batch.clear();
          }
        }
        writeS = (System.nanoTime() - t0) / 1e9;
        c.flush();
        c.compact();
      }
      double totalS = (System.nanoTime() - t0) / 1e9;
      double[] sorted = Arrays.copyOf(lat, batches);
      Arrays.sort(sorted);
      Map<String, Object> recall =
          QuantizationReport.measure(
              d, truth, dir, o.withHnsw(HnswOptions.DEFAULT.withEfSearch(ef)), k, 100, totalS);
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("dataset", name);
      row.put("compaction", mode.name());
      row.put("batches", batches);
      row.put("upsert p50 ms", BaselineReport.pct(sorted, 0.50));
      row.put("upsert p99 ms", BaselineReport.pct(sorted, 0.99));
      row.put("upsert max ms", sorted[sorted.length - 1]);
      row.put("write s", writeS);
      row.put("total s", totalS);
      row.put("recall@10 (ties)", recall.get("recall@10 (ties)"));
      row.put("search p50 ms", recall.get("p50 ms"));
      System.err.println(row);
      report.row(row);
      BenchCli.deleteTree(dir);
    }
    report.write(out, "write-stall");
    System.err.println("wrote " + out.resolve("write-stall.md"));
  }
}

package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.HnswOptions;
import dev.vectordb.VectorStorage;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.Report;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Phase 1 benchmark against the Phase 0 baseline (plan Phase 1 acceptance): exact search through
 * {@code DurableCollection} (float32, and int8 with rerank) on the full datasets, beside the Phase
 * 0 in-memory scan ({@link BaselineReport#run}) measured in the same run. The scan is limited by
 * memory bandwidth, so numbers from another day or another machine load are not comparable.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.Phase1Report --datasets sift-128-euclidean,glove-100-angular
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class Phase1Report {

  private Phase1Report() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/phase1-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Phase 1: durable exact search against the Phase 0 baseline")
            .param("k", k)
            .param("queries (max)", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("row limit", "all")
            .param("memtable limit", CollectionOptions.defaults().memtableLimit())
            .param("int8 oversample", CollectionOptions.DEFAULT_OVERSAMPLE)
            .note(
                "Phase 0 = the in-memory VectorCollection (BaselineReport code), measured in this"
                    + " run just before Phase 1. Phase 1 = DurableCollection: written in batches of"
                    + " 1,000 (flushes and compactions included), reopened, and searched from"
                    + " memory-mapped segments. The page cache is warm.")
            .note(
                "p50 vs Phase 0 = Phase 1 p50 / Phase 0 p50 (below 1 is faster). Cold reads:"
                    + " cold-read.md.")
            .note(
                "Ground truth: the dataset's file. recall@k (ties) uses the ann-benchmarks rule"
                    + " (1e-3 slack).");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      AnnDataset d = BenchData.load(data, name, Integer.MAX_VALUE, queries);
      int[][] truth = d.groundTruth();
      if (truth == null) {
        truth = BenchData.bruteForce(d, k);
      }
      System.err.println("dataset " + name + ": Phase 0 in-memory scan");
      double base = (double) Objects.requireNonNull(BaselineReport.run(d, k, warmup).get("p50 ms"));
      for (VectorStorage storage : List.of(VectorStorage.FLOAT32, VectorStorage.INT8)) {
        Path dir = work.resolve(name + "-" + storage.name().toLowerCase(Locale.ROOT));
        BenchCli.deleteTree(dir);
        // Exact search: these reports measure scans, not the HNSW index.
        CollectionOptions o =
            CollectionOptions.defaults()
                .withStorage(storage, CollectionOptions.DEFAULT_OVERSAMPLE)
                .withHnsw(HnswOptions.OFF);
        double buildS = BenchData.writeDurable(d, dir, o);
        Map<String, Object> m = QuantizationReport.measure(d, truth, dir, o, k, warmup, buildS);
        BenchCli.deleteTree(dir);
        double p50 = (double) Objects.requireNonNull(m.get("p50 ms"));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dataset", name);
        row.put("rows", m.get("rows"));
        row.put("storage", storage.name());
        row.put("recall@" + k + " (ties)", m.get("recall@" + k + " (ties)"));
        row.put("p50 ms", p50);
        row.put("p95 ms", m.get("p95 ms"));
        row.put("QPS", m.get("QPS"));
        row.put("disk MB", m.get("disk MB"));
        row.put("write s", buildS);
        row.put("Phase 0 p50 ms", base);
        row.put("p50 vs Phase 0", p50 / base);
        System.err.println(row);
        report.row(row);
      }
    }
    report.write(out, "phase1-baseline");
    System.err.println("wrote " + out.resolve("phase1-baseline.md"));
  }
}

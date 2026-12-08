package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.FilterStrategy;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Report;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Filtered search on graph segments (ADR-0004 decision 6, plan Phase 2 item 2): recall and latency
 * of each filter strategy for filters that keep 1%, 10%, 50%, and 90% of the rows. Every row has
 * metadata {@code bucket = row % 100}; the filter is {@code bucket < percent}, so it does not
 * depend on the vectors. The reference is exact filtered search on the same collection.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.FilterReport --datasets sift-128-euclidean
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class FilterReport {

  private static final int[] PERCENTS = {1, 2, 5, 10, 20, 50, 90};

  private FilterReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    String name = opt.getOrDefault("datasets", BenchData.SYNTHETIC);
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "300"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "50"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/filter-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Filtered search on HNSW segments")
            .param("dataset", name)
            .param("k", k)
            .param("queries", queries)
            .param("warmup queries", warmup)
            .param("efSearch", HnswOptions.DEFAULT.efSearch())
            .param("minRows (smallest graph segment)", HnswOptions.DEFAULT.minRows())
            .param("filter sample rows per segment", 256)
            .note(
                "Metadata bucket = row % 100; the filter bucket < p keeps p% of the rows and does"
                    + " not depend on the vectors.")
            .note(
                "Reference: exact filtered search on the same collection (graphs off), in this"
                    + " run. recall@k counts a hit when it is in the exact top k or its score is at"
                    + " least the exact k-th score (ties).")
            .note(
                "Strategies apply to graph segments only; smaller segments and the memtable are"
                    + " always scanned exactly.");

    System.err.println("dataset " + name + ": loading");
    AnnDataset d = BenchData.load(data, name, limit, queries);
    Path dir = work.resolve(name);
    BenchCli.deleteTree(dir);
    CollectionOptions base = CollectionOptions.defaults();
    double writeS = BenchData.writeDurable(d, dir, base, row -> Map.of("bucket", row % 100));
    System.err.println("dataset " + name + ": written in " + writeS + " s");
    Metric metric = Metric.parse(d.metric());

    for (int percent : PERCENTS) {
      Predicate<Map<String, Object>> filter =
          m -> ((Number) Objects.requireNonNull(m.get("bucket"))).intValue() < percent;
      List<List<Hit>> exact =
          run(d, dir, metric, base.withHnsw(HnswOptions.OFF), k, filter, 0, null);
      for (FilterStrategy strategy : FilterStrategy.values()) {
        CollectionOptions o = base.withHnsw(HnswOptions.DEFAULT.withFilterStrategy(strategy));
        double[] lat = new double[d.queries().rows()];
        List<List<Hit>> got = run(d, dir, metric, o, k, filter, warmup, lat);
        Arrays.sort(lat);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dataset", name);
        row.put("rows", d.base().rows());
        row.put("filter keeps %", percent);
        row.put("strategy", strategy.name());
        row.put("recall@" + k, recall(exact, got, k));
        row.put("p50 ms", BaselineReport.pct(lat, 0.50));
        row.put("p95 ms", BaselineReport.pct(lat, 0.95));
        System.err.println(row);
        report.row(row);
      }
    }
    BenchCli.deleteTree(dir);
    report.write(out, "filtered-search");
    System.err.println("wrote " + out.resolve("filtered-search.md"));
  }

  private static List<List<Hit>> run(
      AnnDataset d,
      Path dir,
      Metric metric,
      CollectionOptions o,
      int k,
      Predicate<Map<String, Object>> filter,
      int warmup,
      double @Nullable [] lat)
      throws IOException {
    FloatMatrix qs = d.queries();
    List<List<Hit>> all = new ArrayList<>();
    try (DurableCollection c = DurableCollection.open(dir, qs.dim(), metric, o)) {
      for (int i = 0; i < warmup; i++) {
        c.search(qs.row(i % qs.rows()), k, filter);
      }
      for (int i = 0; i < qs.rows(); i++) {
        long s = System.nanoTime();
        all.add(c.search(qs.row(i), k, filter));
        if (lat != null) {
          lat[i] = (System.nanoTime() - s) / 1e6;
        }
      }
    }
    return all;
  }

  private static double recall(List<List<Hit>> exact, List<List<Hit>> got, int k) {
    double found = 0;
    for (int q = 0; q < exact.size(); q++) {
      List<Hit> want = exact.get(q);
      Set<String> ids = new HashSet<>();
      for (Hit h : want) {
        ids.add(h.id());
      }
      float kth = want.isEmpty() ? Float.POSITIVE_INFINITY : want.getLast().score();
      for (Hit h : got.get(q)) {
        if (ids.contains(h.id()) || h.score() >= kth) {
          found++;
        }
      }
    }
    return found / (exact.size() * (double) k);
  }
}

package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.FilterStrategy;
import dev.vectordb.Filters;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Report;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Filtered search with and without the metadata index (plan Phase 6 item 2, ADR-0004 decision 7).
 * One collection indexes the field {@code bucket = row % 100}. Each query runs the filter {@code
 * bucket < p} two ways on the same collection: as {@link Filters#lessThan}, which the index
 * answers, and as a lambda with the same result, which the index cannot read. Each filter runs all
 * its queries in one pass: when the two filters ran query by query in turn, the latency of a query
 * depended on the kind of query before it (lesson L35). The reference for recall is the exact
 * search without the index.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.MetadataIndexReport --datasets sift-128-euclidean
 * </pre>
 *
 * <p>Options: {@code --percents 1,2,5} (filter selectivities in percent), {@code --strategies
 * EXACT,AUTO} (the first one is the reference for recall), {@code --interleave true} (the two
 * filters query by query in turn, as in the Phase 6 run), and {@code --keep true} (keep the
 * collection and reuse it in the next run). A command-line program; it runs on one thread.
 */
public final class MetadataIndexReport {

  private static final String PERCENTS = "1,2,5,10,15,20,50,90";
  private static final String FIELD = "bucket";
  private static final String STRATEGIES = "EXACT,AUTO";

  private MetadataIndexReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    String name = opt.getOrDefault("datasets", BenchData.SYNTHETIC);
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "300"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "50"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/index-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));
    int[] percents =
        Arrays.stream(opt.getOrDefault("percents", PERCENTS).split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    List<FilterStrategy> strategies =
        Arrays.stream(opt.getOrDefault("strategies", STRATEGIES).split(","))
            .map(FilterStrategy::valueOf)
            .toList();

    System.err.println("dataset " + name + ": loading");
    AnnDataset d = BenchData.load(data, name, limit, queries);
    boolean keep = Boolean.parseBoolean(opt.getOrDefault("keep", "false"));
    boolean interleave = Boolean.parseBoolean(opt.getOrDefault("interleave", "false"));
    Path dir = work.resolve(name);
    CollectionOptions base = CollectionOptions.defaults().withIndexedFields(Set.of(FIELD));
    if (keep && Files.isDirectory(dir)) {
      System.err.println("dataset " + name + ": reusing " + dir);
    } else {
      BenchCli.deleteTree(dir);
      double writeS = BenchData.writeDurable(d, dir, base, row -> Map.of(FIELD, row % 100));
      System.err.println("dataset " + name + ": written in " + writeS + " s");
    }
    Metric metric = Metric.parse(d.metric());

    long t0 = System.nanoTime();
    try (DurableCollection c = DurableCollection.open(dir, d.base().dim(), metric, base)) {
      System.err.println("opened " + c.size() + " records");
    }
    double openMs = (System.nanoTime() - t0) / 1e6;
    System.err.println("open with index build: " + openMs + " ms");
    Report report = report(name, d, k, queries, warmup, openMs);
    for (int percent : percents) {
      measure(d, dir, metric, base, strategies, interleave, k, warmup, percent, report);
    }
    report.write(out, "metadata-index");
    if (!keep) {
      BenchCli.deleteTree(dir);
    }
    System.err.println("wrote " + out.resolve("metadata-index.md"));
  }

  private static Report report(
      String name, AnnDataset d, int k, int queries, int warmup, double openMs) {
    return new Report("Filtered search with a metadata index")
        .param("dataset", name)
        .param("rows", d.base().rows())
        .param("k", k)
        .param("queries", queries)
        .param("warmup queries", warmup)
        .param("efSearch", HnswOptions.DEFAULT.efSearch())
        .param("minRows (smallest graph segment)", HnswOptions.DEFAULT.minRows())
        .param("open of the collection, with the index build of all segments (ms)", openMs)
        .note(
            "Metadata bucket = row % 100, an indexed field; the filter bucket < p keeps p% of the"
                + " rows and does not depend on the vectors.")
        .note(
            "index = Filters.lessThan, which the metadata index answers; no index = a lambda with"
                + " the same result, which decodes the metadata of rows. Both run on the same"
                + " collection, each filter in its own pass of all queries.")
        .note(
            "Reference: the first strategy (EXACT by default) without the index. recall@k counts a hit when it is in the exact top"
                + " k or its score is at least the exact k-th score (ties).");
  }

  /** Runs both filters for each strategy; adds one row per variant. */
  private static void measure(
      AnnDataset d,
      Path dir,
      Metric metric,
      CollectionOptions base,
      List<FilterStrategy> strategies,
      boolean interleave,
      int k,
      int warmup,
      int percent,
      Report report)
      throws IOException {
    Predicate<Map<String, Object>> indexed = Filters.lessThan(FIELD, percent);
    Predicate<Map<String, Object>> opaque =
        m -> ((Number) Objects.requireNonNull(m.get(FIELD))).intValue() < percent;
    List<Predicate<Map<String, Object>>> filters = List.of(indexed, opaque);
    List<String> labels = List.of("index", "no index");
    FloatMatrix qs = d.queries();
    List<List<Hit>> reference = null;
    for (FilterStrategy strategy : strategies) {
      CollectionOptions o = base.withHnsw(HnswOptions.DEFAULT.withFilterStrategy(strategy));
      double[][] lat = new double[filters.size()][qs.rows()];
      List<List<List<Hit>>> results = new ArrayList<>();
      filters.forEach(f -> results.add(new ArrayList<>()));
      try (DurableCollection c = DurableCollection.open(dir, qs.dim(), metric, o)) {
        for (int i = 0; i < warmup; i++) {
          for (Predicate<Map<String, Object>> f : filters) {
            c.search(qs.row(i % qs.rows()), k, f);
          }
        }
        if (interleave) {
          for (int q = 0; q < qs.rows(); q++) {
            for (int v = 0; v < filters.size(); v++) {
              lat[v][q] = timed(c, qs.row(q), k, filters.get(v), results.get(v));
            }
          }
        } else {
          for (int v = 0; v < filters.size(); v++) {
            for (int q = 0; q < qs.rows(); q++) {
              lat[v][q] = timed(c, qs.row(q), k, filters.get(v), results.get(v));
            }
          }
        }
      }
      if (reference == null) {
        reference = results.get(1); // the first strategy without the index
      }
      for (int v = 0; v < filters.size(); v++) {
        Arrays.sort(lat[v]);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("filter keeps %", percent);
        row.put("strategy", strategy.name());
        row.put("filter", labels.get(v));
        row.put("recall@" + k, FilterReport.recall(reference, results.get(v), k));
        row.put("p50 ms", BaselineReport.pct(lat[v], 0.50));
        row.put("p95 ms", BaselineReport.pct(lat[v], 0.95));
        System.err.println(row);
        report.row(row);
      }
    }
  }

  /** Runs one search, adds its hits to {@code results}, and returns its latency in ms. */
  private static double timed(
      DurableCollection c,
      float[] query,
      int k,
      Predicate<Map<String, Object>> filter,
      List<List<Hit>> results)
      throws IOException {
    long s = System.nanoTime();
    results.add(c.search(query, k, filter));
    return (System.nanoTime() - s) / 1e6;
  }
}

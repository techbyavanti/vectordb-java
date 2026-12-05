package dev.vectordb.bench;

import dev.vectordb.Hit;
import dev.vectordb.VectorCollection;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exact-search baseline: recall@k against ground truth and single-thread latency, per dataset.
 * Writes {@code <out>/<name>.json} and {@code <out>/<name>.md}.
 *
 * <pre>
 * java -Xmx6g -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.BaselineReport \
 *     --datasets synthetic-gaussian,sift-128-euclidean,glove-100-angular
 * </pre>
 *
 * Options: {@code --data DIR} (default {@code data}), {@code --datasets A,B}, {@code --limit N}
 * (rows to index, default all), {@code --queries N} (default 1000), {@code --warmup N} (default
 * 200), {@code --k N} (default 10), {@code --out DIR} (default {@code benchmarks/reports}), {@code
 * --name NAME}.
 */
public final class BaselineReport {

  /** Relative slack for equal distances, as in ann-benchmarks. */
  static final double TIE_EPSILON = 1e-3;

  private BaselineReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    int limit = Integer.parseInt(opt.getOrDefault("limit", "0"));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));
    String name = opt.getOrDefault("name", "exact-baseline");

    Report report =
        new Report("Exact search baseline")
            .param("k", k)
            .param("queries (max)", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("row limit", limit == 0 ? "all" : limit)
            .note(
                "Latency is single-thread wall time per query, after warm-up, measured with System.nanoTime.")
            .note(
                "Ground truth: the dataset's file when all rows are indexed; otherwise an independent double-precision brute force.")
            .note(
                "recall@k compares IDs. recall@k (ties) counts a result whose exact distance is at most the true k-th distance plus 1e-3 (ann-benchmarks rule); it is the primary measure, because datasets such as SIFT contain duplicate vectors.");

    for (String ds : names) {
      System.err.println("dataset " + ds + ": loading");
      AnnDataset d = BenchData.load(data, ds, limit == 0 ? Integer.MAX_VALUE : limit, queries);
      report.row(run(d, k, warmup));
    }
    report.write(out, name);
    System.err.println("wrote " + out.resolve(name + ".md"));
  }

  static Map<String, Object> run(AnnDataset d, int k, int warmup) {
    long t0 = System.nanoTime();
    VectorCollection col = BenchData.build(d);
    double buildS = (System.nanoTime() - t0) / 1e9;

    int[][] truth = d.groundTruth();
    String truthSource = "file";
    if (truth == null) {
      System.err.println("dataset " + d.name() + ": computing brute-force ground truth");
      truth = BenchData.bruteForce(d, k);
      truthSource = "brute force";
    }

    int nq = d.queries().rows();
    for (int i = 0; i < warmup; i++) {
      col.search(d.queries().row(i % nq), k, null);
    }
    double[] lat = new double[nq];
    double recallSum = 0;
    double tieRecallSum = 0;
    for (int i = 0; i < nq; i++) {
      float[] q = d.queries().row(i);
      long s = System.nanoTime();
      List<Hit> hits = col.search(q, k, null);
      lat[i] = (System.nanoTime() - s) / 1e6;
      List<Integer> ids = new ArrayList<>(hits.size());
      for (Hit h : hits) {
        ids.add(Integer.parseInt(h.id()));
      }
      recallSum += Metrics.annRecall(ids, truth[i], k);
      double[] dists = new double[ids.size()];
      for (int j = 0; j < dists.length; j++) {
        dists[j] = BenchData.distance(d, ids.get(j), q);
      }
      double kth = BenchData.distance(d, truth[i][k - 1], q);
      tieRecallSum += Metrics.annRecallWithTies(dists, kth, k, TIE_EPSILON);
    }
    Arrays.sort(lat);

    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", d.name());
    row.put("metric", d.metric());
    row.put("rows", d.base().rows());
    row.put("dim", d.base().dim());
    row.put("queries", nq);
    row.put("ground truth", truthSource);
    row.put("recall@" + k, recallSum / nq);
    row.put("recall@" + k + " (ties)", tieRecallSum / nq);
    row.put("p50 ms", pct(lat, 0.50));
    row.put("p95 ms", pct(lat, 0.95));
    row.put("p99 ms", pct(lat, 0.99));
    row.put("QPS", 1000.0 / Arrays.stream(lat).average().orElse(Double.NaN));
    row.put("build s", buildS);
    System.err.println("dataset " + d.name() + ": " + row);
    return row;
  }

  /** Nearest-rank percentile of a sorted array. */
  static double pct(double[] sorted, double p) {
    int idx = (int) Math.ceil(p * sorted.length) - 1;
    return sorted[Math.max(0, Math.min(sorted.length - 1, idx))];
  }

  private static Map<String, String> parse(String[] args) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < args.length; i++) {
      if (!args[i].startsWith("--") || i + 1 >= args.length) {
        throw new IllegalArgumentException("expected --option value, got: " + args[i]);
      }
      m.put(args[i].substring(2), args[++i]);
    }
    return m;
  }
}

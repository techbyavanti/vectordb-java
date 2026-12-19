package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.PqOptions;
import dev.vectordb.VectorStorage;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Quantized storage against float32 on real datasets (ADR-0005, plan Phase 1 item 9 and Phase 7
 * item 3): recall@k with and without float32 rerank, for several oversample factors, latency, and
 * the bytes that a search scans.
 *
 * <pre>
 * java -Xmx8g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.QuantizationReport --datasets sift-128-euclidean,glove-100-angular \
 *     --limit 200000 --queries 1000
 * </pre>
 *
 * <p>Options: {@code --storages FLOAT32,INT8,PQ} (default: all), {@code --name} (report file name,
 * default {@code int8-quantization}), {@code --limit} (rows, default 200,000; {@code all} for every
 * row). A command-line program; it runs on one thread.
 */
public final class QuantizationReport {

  private static final int[] OVERSAMPLE = {0, 1, 2, 4, 8};

  private QuantizationReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    String limitText = opt.getOrDefault("limit", "200000");
    int limit = limitText.equals("all") ? Integer.MAX_VALUE : Integer.parseInt(limitText);
    List<VectorStorage> storages =
        Arrays.stream(opt.getOrDefault("storages", "FLOAT32,INT8,PQ").split(","))
            .map(VectorStorage::valueOf)
            .toList();
    String reportName = opt.getOrDefault("name", "int8-quantization");
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/quantization-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Quantized storage with float32 rerank")
            .param("k", k)
            .param("queries (max)", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("row limit", limitText)
            .param("PQ dimensions per sub-vector", PqOptions.DEFAULT.subvectorDims())
            .param("memtable limit", CollectionOptions.defaults().memtableLimit())
            .note(
                "Each dataset is written to a DurableCollection (flushes and compactions included),"
                    + " then reopened; every segment is memory-mapped. The page cache is warm.")
            .note(
                "oversample 0 = code scores only (int8 or PQ). oversample n = the scan of the codes"
                    + " keeps k * n candidates, which are rescored with float32.")
            .note(
                "Ground truth: independent double-precision brute force over the indexed rows."
                    + " recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).")
            .note(
                "scan MB = vector bytes that a search reads: the codes of segments that have them,"
                    + " else float32 vectors. PQ codes are written by the merge thread, so every"
                    + " segment of at least 5,000 rows has them after the write.");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      AnnDataset d = BenchData.load(data, name, limit, queries);
      System.err.println("dataset " + name + ": brute-force ground truth");
      int[][] truth = BenchData.bruteForce(d, k);
      for (VectorStorage storage : storages) {
        Path dir = work.resolve(name + "-" + storage.name().toLowerCase(Locale.ROOT));
        BenchCli.deleteTree(dir);
        // Exact search: this report measures scans, not the HNSW index.
        CollectionOptions build =
            CollectionOptions.defaults()
                .withStorage(storage, CollectionOptions.DEFAULT_OVERSAMPLE)
                .withHnsw(HnswOptions.OFF);
        double buildS = BenchData.writeDurable(d, dir, build);
        int[] factors = storage == VectorStorage.FLOAT32 ? new int[] {0} : OVERSAMPLE;
        for (int f : factors) {
          CollectionOptions o = build.withStorage(storage, f);
          report.row(measure(d, truth, dir, o, k, warmup, buildS));
        }
        BenchCli.deleteTree(dir);
      }
    }
    report.write(out, reportName);
    System.err.println("wrote " + out.resolve(reportName + ".md"));
  }

  /** Bytes that a search of segment file {@code f} scans: its codes, else its float32 vectors. */
  private static long scanBytes(Path f) throws IOException {
    String n = f.getFileName().toString();
    long id = Long.parseLong(n.substring("seg_".length(), n.length() - ".seg".length()));
    try (Segment s = Segment.open(f, id)) {
      return s.hasCodes() ? s.codeBytes() : 4L * s.rows() * s.dim();
    }
  }

  static Map<String, Object> measure(
      AnnDataset d, int[][] truth, Path dir, CollectionOptions o, int k, int warmup, double buildS)
      throws IOException {
    FloatMatrix qs = d.queries();
    int nq = qs.rows();
    double[] lat = new double[nq];
    double recall = 0;
    double tieRecall = 0;
    long diskBytes = 0;
    long scanBytes = 0;
    try (DurableCollection c =
        DurableCollection.open(dir, d.base().dim(), Metric.parse(d.metric()), o)) {
      for (Path f : BenchCli.segmentFiles(dir)) {
        diskBytes += Files.size(f);
        scanBytes += scanBytes(f);
      }
      for (int i = 0; i < warmup; i++) {
        c.search(qs.row(i % nq), k, null);
      }
      for (int i = 0; i < nq; i++) {
        float[] q = qs.row(i);
        long s = System.nanoTime();
        List<Hit> hits = c.search(q, k, null);
        lat[i] = (System.nanoTime() - s) / 1e6;
        List<Integer> ids = new ArrayList<>(hits.size());
        for (Hit h : hits) {
          ids.add(Integer.parseInt(h.id()));
        }
        recall += Metrics.annRecall(ids, truth[i], k);
        double[] dists = new double[ids.size()];
        for (int j = 0; j < dists.length; j++) {
          dists[j] = BenchData.distance(d, ids.get(j), q);
        }
        double kth = BenchData.distance(d, truth[i][k - 1], q);
        tieRecall += Metrics.annRecallWithTies(dists, kth, k, BaselineReport.TIE_EPSILON);
      }
    }
    Arrays.sort(lat);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", d.name());
    row.put("rows", d.base().rows());
    row.put("dim", d.base().dim());
    row.put("storage", o.storage().name());
    row.put("oversample", o.storage() == VectorStorage.FLOAT32 ? "-" : o.oversample());
    row.put("scan MB", scanBytes / 1e6);
    row.put("scan bytes per row", (double) scanBytes / d.base().rows());
    row.put("disk MB", diskBytes / 1e6);
    row.put("recall@" + k, recall / nq);
    row.put("recall@" + k + " (ties)", tieRecall / nq);
    row.put("p50 ms", BaselineReport.pct(lat, 0.50));
    row.put("p95 ms", BaselineReport.pct(lat, 0.95));
    row.put("QPS", 1000.0 / Arrays.stream(lat).average().orElse(Double.NaN));
    row.put("build s", buildS);
    System.err.println(row);
    return row;
  }
}

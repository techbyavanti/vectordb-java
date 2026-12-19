package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.VectorStorage;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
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
 * Cold-read search latency, float32 against int8 (ADR-0005, plan Phase 1 item 9): before each
 * query, every segment file is dropped from the page cache ({@link PageCache}), so the scan reads
 * from disk. Reports the bytes each query read and the warm latency for comparison.
 *
 * <pre>
 * java -Xmx8g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.ColdReadReport --datasets sift-128-euclidean,glove-100-angular
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class ColdReadReport {

  private ColdReadReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "30"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/cold-read-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Cold-read search: float32 and int8")
            .param("k", k)
            .param("queries", queries)
            .param("int8 oversample", CollectionOptions.DEFAULT_OVERSAMPLE)
            .param("memtable limit", CollectionOptions.defaults().memtableLimit())
            .note(
                "Cold: before each query, every segment file is dropped from the page cache with"
                    + " msync(MS_INVALIDATE), and mincore confirms that no page is left. The search"
                    + " then reads from the SSD. No root access is needed.")
            .note(
                "read MB/query = segment bytes in the page cache after one cold query (mincore),"
                    + " so the bytes the search read from disk, rounded to pages. Read-ahead"
                    + " counts.")
            .note(
                "Warm: the same queries again with the files in the page cache (after a warm-up"
                    + " pass).")
            .note(
                "Ground truth: the dataset's file when all rows are indexed; otherwise an"
                    + " independent double-precision brute force.");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      AnnDataset d = BenchData.load(data, name, limit, queries);
      int[][] truth = d.groundTruth();
      if (truth == null) {
        System.err.println("dataset " + name + ": brute-force ground truth");
        truth = BenchData.bruteForce(d, k);
      }
      for (VectorStorage storage : List.of(VectorStorage.FLOAT32, VectorStorage.INT8)) {
        Path dir = work.resolve(name + "-" + storage.name().toLowerCase(Locale.ROOT));
        BenchCli.deleteTree(dir);
        // Exact search: these reports measure scans, not the HNSW index.
        CollectionOptions o =
            CollectionOptions.defaults()
                .withStorage(storage, CollectionOptions.DEFAULT_OVERSAMPLE)
                .withHnsw(HnswOptions.OFF);
        System.err.println("dataset " + name + ", " + storage + ": writing");
        double buildS = BenchData.writeDurable(d, dir, o);
        Map<String, Object> row = measure(d, truth, dir, o, k);
        row.put("build s", buildS);
        System.err.println(row);
        report.row(row);
        BenchCli.deleteTree(dir);
      }
    }
    report.write(out, "cold-read");
    System.err.println("wrote " + out.resolve("cold-read.md"));
  }

  private static Map<String, Object> measure(
      AnnDataset d, int[][] truth, Path dir, CollectionOptions o, int k) throws IOException {
    FloatMatrix qs = d.queries();
    int nq = qs.rows();
    double[] cold = new double[nq];
    double[] warm = new double[nq];
    double recall = 0;
    long readBytes = 0;
    long diskBytes = 0;
    try (DurableCollection c =
        DurableCollection.open(dir, d.base().dim(), Metric.parse(d.metric()), o)) {
      List<Path> segments = BenchCli.segmentFiles(dir);
      for (Path f : segments) {
        diskBytes += Files.size(f);
      }
      for (int i = 0; i < nq; i++) {
        for (Path f : segments) {
          PageCache.evict(f);
        }
        long s = System.nanoTime();
        List<Hit> hits = c.search(qs.row(i), k, null);
        cold[i] = (System.nanoTime() - s) / 1e6;
        for (Path f : segments) {
          readBytes += PageCache.residentBytes(f);
        }
        List<Integer> ids = new ArrayList<>(hits.size());
        for (Hit h : hits) {
          ids.add(Integer.parseInt(h.id()));
        }
        recall += Metrics.annRecall(ids, truth[i], k);
      }
      for (int i = 0; i < nq; i++) {
        c.search(qs.row(i), k, null); // warm-up pass
      }
      for (int i = 0; i < nq; i++) {
        long s = System.nanoTime();
        c.search(qs.row(i), k, null);
        warm[i] = (System.nanoTime() - s) / 1e6;
      }
    }
    Arrays.sort(cold);
    Arrays.sort(warm);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", d.name());
    row.put("rows", d.base().rows());
    row.put("dim", d.base().dim());
    row.put("storage", o.storage().name());
    row.put("disk MB", diskBytes / 1e6);
    row.put("read MB/query", readBytes / 1e6 / nq);
    row.put("recall@" + k, recall / nq);
    row.put("cold p50 ms", BaselineReport.pct(cold, 0.50));
    row.put("cold p95 ms", BaselineReport.pct(cold, 0.95));
    row.put("warm p50 ms", BaselineReport.pct(warm, 0.50));
    return row;
  }
}

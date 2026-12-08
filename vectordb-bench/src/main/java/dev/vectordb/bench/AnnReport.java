package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.HnswOptions;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.Report;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HNSW recall against latency (ADR-0004, plan Phase 2 item 1): one collection per dataset, built
 * with graphs, then searched exactly (graphs off) and with a sweep of {@code efSearch}, all in the
 * same run (lesson L20).
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.AnnReport --datasets sift-128-euclidean
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class AnnReport {

  private AnnReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    int[] efs =
        Arrays.stream(opt.getOrDefault("ef", "10,20,40,80,160,320").split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    HnswOptions base =
        new HnswOptions(
            Integer.parseInt(opt.getOrDefault("m", Integer.toString(HnswOptions.DEFAULT.m()))),
            Integer.parseInt(
                opt.getOrDefault("efc", Integer.toString(HnswOptions.DEFAULT.efConstruction()))),
            HnswOptions.DEFAULT.efSearch(),
            HnswOptions.DEFAULT.minRows(),
            HnswOptions.DEFAULT.filterStrategy());
    // Several values compare layouts in one run: each gets its own collection.
    int[] minRowsList =
        Arrays.stream(
                opt.getOrDefault("min-rows", Integer.toString(HnswOptions.DEFAULT.minRows()))
                    .split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    Path work = Path.of(opt.getOrDefault("work", "target/ann-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));
    String reportName = opt.getOrDefault("name", "hnsw");

    Report report =
        new Report("HNSW: recall against latency")
            .param("k", k)
            .param("queries (max)", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("row limit", limit == Integer.MAX_VALUE ? "all" : limit)
            .param("M", base.m())
            .param("efConstruction", base.efConstruction())
            .param("minRows (smallest graph segment)", Arrays.toString(minRowsList))
            .param("memtable limit", CollectionOptions.defaults().memtableLimit())
            .param("seed", 42)
            .note(
                "Each dataset is written to one DurableCollection in batches of 1,000; flushes and"
                    + " compactions (with graph builds) are in 'write s'. The collection is then"
                    + " reopened for each row. The page cache is warm.")
            .note(
                "exact = the same collection reopened with graphs off. speedup = exact p50 / p50,"
                    + " measured in this run (lesson L20).")
            .note(
                "Search visits every segment: graph segments with HNSW, smaller segments and the"
                    + " memtable exactly. 'exact rows' = rows outside graphs.")
            .note(
                "recall@k (ties) uses the ann-benchmarks rule (1e-3 slack); ground truth is the"
                    + " dataset's file when all rows are indexed, otherwise a double-precision brute"
                    + " force.");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      AnnDataset d = BenchData.load(data, name, limit, queries);
      int[][] truth = d.groundTruth();
      if (truth == null) {
        System.err.println("dataset " + name + ": brute-force ground truth");
        truth = BenchData.bruteForce(d, k);
      }
      Double exactP50 = null;
      for (int minRows : minRowsList) {
        HnswOptions hnsw = base.withMinRows(minRows);
        Path dir = work.resolve(name + "-" + minRows);
        BenchCli.deleteTree(dir);
        CollectionOptions build = CollectionOptions.defaults().withHnsw(hnsw);
        System.err.println("dataset " + name + ", minRows " + minRows + ": writing with graphs");
        double writeS = BenchData.writeDurable(d, dir, build);
        Map<String, Object> layout = layout(dir, hnsw);
        System.err.println("dataset " + name + ": layout " + layout);
        if (exactP50 == null) {
          Map<String, Object> exact =
              QuantizationReport.measure(
                  d, truth, dir, build.withHnsw(HnswOptions.OFF), k, warmup, writeS);
          exactP50 = (double) Objects.requireNonNull(exact.get("p50 ms"));
          report.row(row(name, "exact", "-", exact, exactP50, writeS, layout, k));
        }
        for (int ef : efs) {
          Map<String, Object> m =
              QuantizationReport.measure(
                  d, truth, dir, build.withHnsw(hnsw.withEfSearch(ef)), k, warmup, writeS);
          report.row(
              row(
                  name,
                  Integer.toString(ef),
                  Integer.toString(minRows),
                  m,
                  exactP50,
                  writeS,
                  layout,
                  k));
        }
        BenchCli.deleteTree(dir);
      }
    }
    report.write(out, reportName);
    System.err.println("wrote " + out.resolve(reportName + ".md"));
  }

  private static Map<String, Object> row(
      String dataset,
      String ef,
      String minRows,
      Map<String, Object> m,
      double exactP50,
      double writeS,
      Map<String, Object> layout,
      int k) {
    double p50 = (double) Objects.requireNonNull(m.get("p50 ms"));
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", dataset);
    row.put("rows", m.get("rows"));
    row.put("minRows", minRows);
    row.put("efSearch", ef);
    row.put("recall@" + k + " (ties)", m.get("recall@" + k + " (ties)"));
    row.put("p50 ms", p50);
    row.put("p95 ms", m.get("p95 ms"));
    row.put("QPS", m.get("QPS"));
    row.put("speedup", exactP50 / p50);
    row.putAll(layout);
    row.put("write s", writeS);
    System.err.println(row);
    return row;
  }

  /** Segments, graph segments, rows outside graphs, and level-0 graph size. */
  private static Map<String, Object> layout(Path dir, HnswOptions hnsw) throws IOException {
    int segments = 0;
    int graphs = 0;
    long graphRows = 0;
    long exactRows = 0;
    for (Path f : BenchCli.segmentFiles(dir)) {
      String n = f.getFileName().toString();
      long id = Long.parseLong(n.substring("seg_".length(), n.length() - ".seg".length()));
      try (Segment s = Segment.open(f, id)) {
        segments++;
        if (s.graph() != null) {
          graphs++;
          graphRows += s.rows();
        } else {
          exactRows += s.rows();
        }
      }
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("segments", segments);
    m.put("graph segments", graphs);
    m.put("exact rows", exactRows);
    m.put("graph MB (level 0)", graphRows * 4L * (1 + 2L * hnsw.m()) / 1e6);
    return m;
  }
}

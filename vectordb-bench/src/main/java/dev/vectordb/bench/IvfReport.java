package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.HnswOptions;
import dev.vectordb.IndexKind;
import dev.vectordb.IvfOptions;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.Report;
import dev.vectordb.storage.IvfLists;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A graph index (HNSW) against a clustering index (IVF) on the same data, in one run (plan Phase 7
 * item 2, ADR-0004 decision 9). Each dataset is written three times with the same options except
 * the index: without an index (the build-time baseline), with HNSW graphs, and with IVF lists. Then
 * exact search, an {@code efSearch} sweep, and an {@code nprobe} sweep are measured.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.IvfReport --datasets sift-128-euclidean,glove-100-angular
 * </pre>
 *
 * <p>Options: {@code --ef 10,20,...}, {@code --nprobe 1,2,...}, {@code --queries}, {@code
 * --warmup}, {@code --limit}. A command-line program; it runs on one thread.
 */
public final class IvfReport {

  private IvfReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    List<String> names = List.of(opt.getOrDefault("datasets", BenchData.SYNTHETIC).split(","));
    int limit = Integer.parseInt(opt.getOrDefault("limit", Integer.toString(Integer.MAX_VALUE)));
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    int[] efs = ints(opt.getOrDefault("ef", "10,20,40,80,160,320"));
    int[] probes = ints(opt.getOrDefault("nprobe", "1,2,4,8,16,32,64,128"));
    Path work = Path.of(opt.getOrDefault("work", "target/ivf-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    CollectionOptions base = CollectionOptions.defaults();
    Report report =
        new Report("Graph (HNSW) against clustering (IVF)")
            .param("k", k)
            .param("queries (max)", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("row limit", limit == Integer.MAX_VALUE ? "all" : limit)
            .param("HNSW M, efConstruction", base.hnsw().m() + ", " + base.hnsw().efConstruction())
            .param("minRows (both indexes)", base.hnsw().minRows())
            .param("IVF lists per segment", "round(sqrt(rows))")
            .param("memtable limit", base.memtableLimit())
            .note(
                "Each dataset is written three times in batches of 1,000, with flushes and"
                    + " background merges: without an index, with HNSW, and with IVF. 'write s'"
                    + " waits for every merge; 'index build s' = write s - write s without an"
                    + " index.")
            .note(
                "exact = the HNSW collection reopened with graphs off. speedup = exact p50 / p50,"
                    + " in this run (lesson L20). The page cache is warm.")
            .note(
                "'index MB' = level-0 graph slots (HNSW) or centroids and list starts (IVF), in"
                    + " the segment files. IVF keeps the rows in list order, so it needs no"
                    + " other per-row data.")
            .note("recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      AnnDataset d = BenchData.load(data, name, limit, queries);
      int[][] truth = d.groundTruth();
      if (truth == null) {
        truth = BenchData.bruteForce(d, k);
      }
      double plainS = write(d, work.resolve(name + "-plain"), base.withHnsw(HnswOptions.OFF));
      BenchCli.deleteTree(work.resolve(name + "-plain"));

      Path hnswDir = work.resolve(name + "-hnsw");
      double hnswS = write(d, hnswDir, base);
      Map<String, Object> exact =
          QuantizationReport.measure(
              d, truth, hnswDir, base.withHnsw(HnswOptions.OFF), k, warmup, hnswS);
      double exactP50 = p50(exact);
      Layout hnswLayout = layout(hnswDir, base.hnsw());
      report.row(row(name, "exact", "-", exact, exactP50, hnswS, plainS, hnswLayout, k));
      for (int ef : efs) {
        CollectionOptions o = base.withHnsw(base.hnsw().withEfSearch(ef));
        Map<String, Object> m = QuantizationReport.measure(d, truth, hnswDir, o, k, warmup, hnswS);
        report.row(
            row(
                name,
                "HNSW efSearch",
                Integer.toString(ef),
                m,
                exactP50,
                hnswS,
                plainS,
                hnswLayout,
                k));
      }
      BenchCli.deleteTree(hnswDir);

      Path ivfDir = work.resolve(name + "-ivf");
      CollectionOptions ivf = base.withIndex(IndexKind.IVF);
      double ivfS = write(d, ivfDir, ivf);
      Layout ivfLayout = layout(ivfDir, base.hnsw());
      for (int nprobe : probes) {
        CollectionOptions o = ivf.withIvf(IvfOptions.DEFAULT.withNprobe(nprobe));
        Map<String, Object> m = QuantizationReport.measure(d, truth, ivfDir, o, k, warmup, ivfS);
        report.row(
            row(
                name,
                "IVF nprobe",
                Integer.toString(nprobe),
                m,
                exactP50,
                ivfS,
                plainS,
                ivfLayout,
                k));
      }
      BenchCli.deleteTree(ivfDir);
    }
    report.write(out, "ivf-hnsw");
    System.err.println("wrote " + out.resolve("ivf-hnsw.md"));
  }

  private static int[] ints(String csv) {
    return Arrays.stream(csv.split(",")).mapToInt(Integer::parseInt).toArray();
  }

  private static double write(AnnDataset d, Path dir, CollectionOptions o) throws IOException {
    BenchCli.deleteTree(dir);
    System.err.println("writing " + dir);
    double s = BenchData.writeDurable(d, dir, o);
    System.err.println("written " + dir + " in " + s + " s");
    return s;
  }

  private static double p50(Map<String, Object> m) {
    return (double) Objects.requireNonNull(m.get("p50 ms"));
  }

  /** Segments, indexed segments, rows outside an index, lists, and index bytes. */
  private record Layout(int segments, int indexed, long exactRows, long lists, double indexMb) {}

  private static Layout layout(Path dir, HnswOptions hnsw) throws IOException {
    int segments = 0;
    int indexed = 0;
    long exactRows = 0;
    long lists = 0;
    long bytes = 0;
    for (Path f : BenchCli.segmentFiles(dir)) {
      String n = f.getFileName().toString();
      long id = Long.parseLong(n.substring("seg_".length(), n.length() - ".seg".length()));
      try (Segment s = Segment.open(f, id)) {
        segments++;
        IvfLists ivf = s.ivf();
        if (s.graph() != null) {
          indexed++;
          bytes += s.rows() * 4L * (1 + 2L * hnsw.m());
        } else if (ivf != null) {
          indexed++;
          lists += ivf.lists();
          bytes += 4L + 4L * ivf.lists() * (long) s.dim() + 4L * (ivf.lists() + 1);
        } else {
          exactRows += s.rows();
        }
      }
    }
    return new Layout(segments, indexed, exactRows, lists, bytes / 1e6);
  }

  private static Map<String, Object> row(
      String dataset,
      String index,
      String setting,
      Map<String, Object> m,
      double exactP50,
      double writeS,
      double plainS,
      Layout layout,
      int k) {
    double p50 = p50(m);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", dataset);
    row.put("rows", m.get("rows"));
    row.put("index", index);
    row.put("setting", setting);
    row.put("recall@" + k + " (ties)", m.get("recall@" + k + " (ties)"));
    row.put("p50 ms", p50);
    row.put("p95 ms", m.get("p95 ms"));
    row.put("speedup", exactP50 / p50);
    row.put("segments", layout.segments());
    row.put("indexed segments", layout.indexed());
    row.put("exact rows", layout.exactRows());
    row.put("lists", layout.lists());
    row.put("index MB", layout.indexMb());
    row.put("write s", writeS);
    row.put("index build s", writeS - plainS);
    System.err.println(row);
    return row;
  }
}

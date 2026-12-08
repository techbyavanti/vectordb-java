package dev.vectordb.bench;

import dev.vectordb.eval.Report;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The scans of {@link SegmentScanBench}, run round-robin in one JVM (ADR-0010, lesson L30): each
 * round times one call of every variant, so a change of machine load during the run affects all
 * variants alike. Reports the median and p90 of the rounds and the ratios that the plan's
 * acceptance uses.
 *
 * <pre>
 * java -Xmx6g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.ScanKernelReport --rounds 200
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class ScanKernelReport {

  private ScanKernelReport() {}

  private static double time(Map<String, Double> median, String variant) {
    return Objects.requireNonNull(median.get(variant), variant);
  }

  /** One timed scan: a name for the report and the call. */
  private record Variant(String name, Supplier<float[]> scan) {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    int rows = Integer.parseInt(opt.getOrDefault("rows", "100000"));
    int rounds = Integer.parseInt(opt.getOrDefault("rounds", "200"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "50"));
    List<Integer> dims =
        Arrays.stream(opt.getOrDefault("dims", "128,768").split(","))
            .map(Integer::valueOf)
            .toList();
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Scan loops: scalar and Vector API, float32 and int8, round-robin")
            .param("rows", rows)
            .param("rounds", rounds)
            .param("warm-up rounds", warmup)
            .note(
                "Each round runs every variant of one dimension once, in a fixed order, so load"
                    + " changes during the run affect all variants alike (lesson L30). One call"
                    + " scores all rows against one query (dot product). Vectors are random"
                    + " Gaussian, in memory-mapped segment files in the page cache.")
            .note(
                "v0.3.0 rows: the loops of v0.3.0 over off-heap copies of the same data; they do"
                    + " not use a kernel set.");

    for (int dim : dims) {
      List<SegmentScanBench> states = new ArrayList<>();
      List<Variant> variants = new ArrayList<>();
      for (SegmentScanBench.Kernels k : SegmentScanBench.Kernels.values()) {
        SegmentScanBench b = new SegmentScanBench();
        b.rows = rows;
        b.dim = dim;
        b.kernels = k;
        b.setup();
        states.add(b);
        variants.add(new Variant("float32 " + k, b::float32));
        variants.add(new Variant("int8 " + k, b::int8));
      }
      SegmentScanBench base = states.get(0);
      variants.add(new Variant("float32 v0.3.0", base::float32V030));
      variants.add(new Variant("int8 v0.3.0", base::int8V030));

      double[][] ms = new double[variants.size()][rounds];
      for (int r = -warmup; r < rounds; r++) {
        for (int v = 0; v < variants.size(); v++) {
          long start = System.nanoTime();
          float[] scores = variants.get(v).scan().get();
          long nanos = System.nanoTime() - start;
          if (scores.length != rows) {
            throw new IllegalStateException("wrong result length");
          }
          if (r >= 0) {
            ms[v][r] = nanos / 1e6;
          }
        }
      }
      Map<String, Double> median = new LinkedHashMap<>();
      for (int v = 0; v < variants.size(); v++) {
        double[] t = ms[v];
        Arrays.sort(t);
        median.put(variants.get(v).name(), BaselineReport.pct(t, 0.50));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dim", dim);
        row.put("variant", variants.get(v).name());
        row.put("median ms", BaselineReport.pct(t, 0.50));
        row.put("p90 ms", BaselineReport.pct(t, 0.90));
        System.err.println(row);
        report.row(row);
      }
      for (SegmentScanBench.Kernels k : SegmentScanBench.Kernels.values()) {
        report.note(
            String.format(
                Locale.ROOT,
                "dim %d, %s: int8 is %.2f times faster than float32; %.2f times faster than the"
                    + " v0.3.0 int8 loop.",
                dim,
                k,
                time(median, "float32 " + k) / time(median, "int8 " + k),
                time(median, "int8 v0.3.0") / time(median, "int8 " + k)));
      }
      report.note(
          String.format(
              Locale.ROOT,
              "dim %d: vectorized float32 is %.2f times faster than scalar float32; scalar float32"
                  + " takes %.2f times the time of the v0.3.0 float32 loop.",
              dim,
              time(median, "float32 SCALAR") / time(median, "float32 VECTORIZED"),
              time(median, "float32 SCALAR") / time(median, "float32 v0.3.0")));
      for (SegmentScanBench b : states) {
        b.tearDown();
      }
    }
    report.write(out, "scan-kernels");
    System.err.println("wrote " + out.resolve("scan-kernels.md"));
  }
}

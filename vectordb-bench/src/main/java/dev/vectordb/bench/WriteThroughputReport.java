package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.Durability;
import dev.vectordb.DurableCollection;
import dev.vectordb.Metric;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.Report;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Write throughput of {@link DurableCollection} for batch sizes 1, 100, and 1,000, with durability
 * per request and per interval (plan Phase 1 item 1, ADR-0001 decision 1).
 *
 * <pre>
 * java -Xmx4g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.WriteThroughputReport --records 20000 --dim 128
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class WriteThroughputReport {

  private WriteThroughputReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    int records = Integer.parseInt(opt.getOrDefault("records", "20000"));
    int dim = Integer.parseInt(opt.getOrDefault("dim", "128"));
    int[] batchSizes =
        Arrays.stream(opt.getOrDefault("batches", "1,100,1000").split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    Duration interval = Duration.ofMillis(Long.parseLong(opt.getOrDefault("interval-ms", "200")));
    Path work = Path.of(opt.getOrDefault("work", "target/write-throughput-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    List<VectorRecord> data = records(records, dim, 42);
    CollectionOptions base = CollectionOptions.defaults();
    Report report =
        new Report("Write throughput with group commit")
            .param("records per run", records)
            .param("dim", dim)
            .param("metric", "DOT")
            .param("memtable limit", base.memtableLimit())
            .param("sync interval (INTERVAL)", interval.toMillis() + " ms")
            .note(
                "Each run writes all records to a new DurableCollection, then closes it. Flushes"
                    + " and compactions that the writes start are included.")
            .note(
                "records/s = records / time from open to the end of close; close drains the last"
                    + " INTERVAL writes, so every record is durable at the end of the time.")
            .note(
                "batch p50/p99 = time of one upsert call. REQUEST: append, force, records table,"
                    + " memtable. INTERVAL: append only, except when a flush is due.")
            .note(
                "One writer thread. On macOS, FileChannel.force and the SQLite commit points use"
                    + " F_FULLFSYNC (JDK-8080589; PRAGMA fullfsync=ON), which flushes the drive"
                    + " cache. One force cost 3.8 ms on this machine.");

    // JIT warm-up run, not reported.
    run(data.subList(0, Math.min(records, 5_000)), 100, base, work.resolve("warmup"));
    for (Durability durability : Durability.values()) {
      CollectionOptions o = base.withDurability(durability, interval);
      for (int batch : batchSizes) {
        Map<String, Object> row = run(data, batch, o, work.resolve(durability + "-" + batch));
        System.err.println(row);
        report.row(row);
      }
    }
    BenchCli.deleteTree(work);
    report.write(out, "write-throughput");
    System.err.println("wrote " + out.resolve("write-throughput.md"));
  }

  private static Map<String, Object> run(
      List<VectorRecord> data, int batchSize, CollectionOptions options, Path dir)
      throws IOException {
    BenchCli.deleteTree(dir);
    int dim = data.getFirst().vector().length;
    int batches = (data.size() + batchSize - 1) / batchSize;
    double[] lat = new double[batches];
    long t0 = System.nanoTime();
    try (DurableCollection c = DurableCollection.open(dir, dim, Metric.DOT, options)) {
      for (int b = 0; b < batches; b++) {
        List<VectorRecord> batch =
            data.subList(b * batchSize, Math.min(data.size(), (b + 1) * batchSize));
        long s = System.nanoTime();
        c.upsert(batch);
        lat[b] = (System.nanoTime() - s) / 1e6;
      }
    }
    double seconds = (System.nanoTime() - t0) / 1e9;
    BenchCli.deleteTree(dir);
    Arrays.sort(lat);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("durability", options.durability().name());
    row.put("batch size", batchSize);
    row.put("records/s", data.size() / seconds);
    row.put("batches/s", batches / seconds);
    row.put("batch p50 ms", BaselineReport.pct(lat, 0.50));
    row.put("batch p99 ms", BaselineReport.pct(lat, 0.99));
    row.put("total s", seconds);
    return row;
  }

  private static List<VectorRecord> records(int n, int dim, long seed) {
    Random rnd = new Random(seed);
    List<VectorRecord> out = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      float[] v = new float[dim];
      for (int j = 0; j < dim; j++) {
        v[j] = (float) rnd.nextGaussian();
      }
      out.add(new VectorRecord(Integer.toString(i), v, Map.of("group", i % 10)));
    }
    return out;
  }
}

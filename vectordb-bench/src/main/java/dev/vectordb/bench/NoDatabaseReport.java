package dev.vectordb.bench;

import com.fasterxml.jackson.databind.JsonNode;
import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.VectorCollection;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * When a vector database is not needed (plan Phase 7 item 4, ADR-0013): exact and approximate
 * search over the same rows with NumPy, FAISS, the in-memory Java array of Phase 0, the core
 * library ({@link DurableCollection}), and the HTTP service, at several sizes, in one run on one
 * machine (lesson L20). Every option answers one query at a time on one thread.
 *
 * <p>For each size, the report runs {@code scripts/eval/index_libraries.py} (NumPy and FAISS) as a
 * child process, measures the Java options in this process, and starts the server JAR on the
 * collection that the core library wrote.
 *
 * <pre>
 * java -Xmx10g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.NoDatabaseReport \
 *     --dataset sift-128-euclidean --sizes 10000,100000,1000000 \
 *     --server-jar vectordb-server/target/vectordb-server-0.7.0-SNAPSHOT.jar
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class NoDatabaseReport {

  private static final String COLLECTION = "bench";
  private static final int[] EF = {40, 100};

  private NoDatabaseReport() {}

  /** One search: the IDs of the best {@code k} rows, best first. */
  @FunctionalInterface
  private interface Search {
    List<Integer> run(float[] query) throws IOException, InterruptedException;
  }

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path data = Path.of(opt.getOrDefault("data", "data"));
    String name = opt.getOrDefault("dataset", "sift-128-euclidean");
    int[] sizes =
        Arrays.stream(opt.getOrDefault("sizes", "10000,100000,1000000").split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    int queries = Integer.parseInt(opt.getOrDefault("queries", "1000"));
    int warmup = Integer.parseInt(opt.getOrDefault("warmup", "200"));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path serverJar = Path.of(opt.getOrDefault("server-jar", ""));
    Path python = Path.of(opt.getOrDefault("python", ".venv/bin/python"));
    Path work = Path.of(opt.getOrDefault("work", "target/no-vectordb"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));
    if (!Files.isRegularFile(serverJar)) {
      throw new IllegalArgumentException("--server-jar must name the server JAR");
    }

    Report report =
        new Report("When a vector database is not needed")
            .param("dataset", name)
            .param("k", k)
            .param("queries", queries)
            .param("warmup queries", warmup)
            .param("threads", 1)
            .param("HNSW M, efConstruction (all graphs)", "16, 100")
            .note(
                "All options search the same first N rows of the dataset, one query at a time on"
                    + " one thread (BLAS and OpenMP threads set to 1), in this one run.")
            .note(
                "recall@k (ties): ann-benchmarks rule, against a double-precision brute force over"
                    + " the same rows.")
            .note(
                "'load or build s': NumPy = norms of the rows; FAISS = add (and graph build);"
                    + " Java array = upsert; core library = write with flushes and background"
                    + " merges (graph builds included); HTTP service = start of the server JAR on"
                    + " the written collection until it is ready.")
            .note(
                "'data and index MB': the vectors and the index in memory (NumPy, FAISS, Java"
                    + " array), or the collection files on disk (core library, HTTP service)."
                    + " 'process MB' = resident memory of the server process after the queries.");

    for (int size : sizes) {
      System.err.println("size " + size + ": loading");
      AnnDataset d = BenchData.load(data, name, size, queries);
      int[][] truth = BenchData.bruteForce(d, k);
      Path pyOut = work.resolve("python-" + size + ".json");
      runPython(python, data, name, size, queries, warmup, k, pyOut);
      for (JsonNode r : BenchServer.JSON.readTree(pyOut.toFile()).get("rows")) {
        report.row(
            row(
                r.get("option").asText(),
                r.get("setting").asText(),
                size,
                r.get("recall@" + k + " (ties)").asDouble(),
                r.get("p50 ms").asDouble(),
                r.get("p95 ms").asDouble(),
                r.get("load or build s").asDouble(),
                r.get("data and index MB").asDouble(),
                -1,
                k));
      }
      measureJava(d, truth, size, k, warmup, work, serverJar, report);
    }
    report.write(out, "no-vectordb");
    System.err.println("wrote " + out.resolve("no-vectordb.md"));
  }

  private static void runPython(
      Path python, Path data, String name, int size, int queries, int warmup, int k, Path out)
      throws IOException, InterruptedException {
    Files.createDirectories(out.getParent());
    Process p =
        new ProcessBuilder(
                python.toString(),
                "-I",
                "scripts/eval/index_libraries.py",
                "--data",
                data.toString(),
                "--dataset",
                name,
                "--rows",
                Integer.toString(size),
                "--queries",
                Integer.toString(queries),
                "--warmup",
                Integer.toString(warmup),
                "--k",
                Integer.toString(k),
                "--out",
                out.toString())
            .inheritIO()
            .start();
    if (p.waitFor() != 0) {
      throw new IOException("index_libraries.py failed for " + size + " rows");
    }
  }

  private static void measureJava(
      AnnDataset d,
      int[][] truth,
      int size,
      int k,
      int warmup,
      Path work,
      Path serverJar,
      Report report)
      throws IOException, InterruptedException {
    long t0 = System.nanoTime();
    VectorCollection array = BenchData.build(d);
    double arrayS = (System.nanoTime() - t0) / 1e9;
    double arrayMb = 4.0 * d.base().rows() * d.base().dim() / 1e6;
    report.row(
        measure(
            "java array exact",
            "-",
            d,
            truth,
            q -> ids(array.search(q, k, null)),
            k,
            warmup,
            arrayS,
            arrayMb,
            -1));

    Path dataDir = work.resolve("server-data-" + size);
    Path dir = dataDir.resolve(COLLECTION);
    BenchCli.deleteTree(dataDir);
    CollectionOptions options = CollectionOptions.defaults();
    double writeS = BenchData.writeDurable(d, dir, options);
    double diskMb = directoryBytes(dir) / 1e6;
    Metric metric = Metric.parse(d.metric());
    try (DurableCollection c =
        DurableCollection.open(dir, d.base().dim(), metric, options.withHnsw(HnswOptions.OFF))) {
      report.row(
          measure(
              "core library exact",
              "-",
              d,
              truth,
              q -> ids(c.search(q, k, null)),
              k,
              warmup,
              writeS,
              diskMb,
              -1));
    }
    for (int ef : EF) {
      CollectionOptions o = options.withHnsw(HnswOptions.DEFAULT.withEfSearch(ef));
      try (DurableCollection c = DurableCollection.open(dir, d.base().dim(), metric, o)) {
        report.row(
            measure(
                "core library hnsw",
                "efSearch " + ef,
                d,
                truth,
                q -> ids(c.search(q, k, null)),
                k,
                warmup,
                writeS,
                diskMb,
                -1));
      }
    }
    measureService(d, truth, size, k, warmup, work, serverJar, dataDir, diskMb, report);
  }

  /** The service on the collection that the core library wrote: HNSW with the service defaults. */
  private static void measureService(
      AnnDataset d,
      int[][] truth,
      int size,
      int k,
      int warmup,
      Path work,
      Path serverJar,
      Path dataDir,
      double diskMb,
      Report report)
      throws IOException, InterruptedException {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    int port = BenchServer.freePort();
    URI base = URI.create("http://localhost:" + port);
    long t0 = System.nanoTime();
    Process server =
        BenchServer.start(
            serverJar, dataDir, port, List.of(), work.resolve("server-" + size + ".log"));
    try {
      BenchServer.waitUntilReady(http, base);
      double startS = (System.nanoTime() - t0) / 1e9;
      String path = "/v1/collections/" + COLLECTION + "/search";
      Search search =
          q -> {
            String body =
                BenchServer.send(
                    http,
                    BenchServer.post(base, path, Map.of("mode", "vector", "vector", q, "k", k)),
                    200);
            List<Integer> ids = new ArrayList<>(k);
            for (JsonNode hit : BenchServer.JSON.readTree(body).get("hits")) {
              ids.add(Integer.parseInt(hit.get("id").asText()));
            }
            return ids;
          };
      Map<String, Object> m =
          measure(
              "http service",
              "efSearch " + HnswOptions.DEFAULT.efSearch(),
              d,
              truth,
              search,
              k,
              warmup,
              startS,
              diskMb,
              -1);
      m.put("process MB", BenchServer.residentMb(server));
      System.err.println(m);
      report.row(m);
    } finally {
      BenchServer.stop(server);
    }
  }

  private static Map<String, Object> measure(
      String option,
      String setting,
      AnnDataset d,
      int[][] truth,
      Search search,
      int k,
      int warmup,
      double buildS,
      double memoryMb,
      double processMb)
      throws IOException, InterruptedException {
    FloatMatrix qs = d.queries();
    int nq = qs.rows();
    for (int i = 0; i < warmup; i++) {
      search.run(qs.row(i % nq));
    }
    double[] lat = new double[nq];
    double tieRecall = 0;
    for (int i = 0; i < nq; i++) {
      float[] q = qs.row(i);
      long s = System.nanoTime();
      List<Integer> ids = search.run(q);
      lat[i] = (System.nanoTime() - s) / 1e6;
      double[] dists = new double[ids.size()];
      for (int j = 0; j < dists.length; j++) {
        dists[j] = BenchData.distance(d, ids.get(j), q);
      }
      double kth = BenchData.distance(d, truth[i][k - 1], q);
      tieRecall += Metrics.annRecallWithTies(dists, kth, k, BaselineReport.TIE_EPSILON);
    }
    Arrays.sort(lat);
    return row(
        option,
        setting,
        d.base().rows(),
        tieRecall / nq,
        BaselineReport.pct(lat, 0.50),
        BaselineReport.pct(lat, 0.95),
        buildS,
        memoryMb,
        processMb,
        k);
  }

  private static Map<String, Object> row(
      String option,
      String setting,
      int rows,
      double recall,
      double p50,
      double p95,
      double buildS,
      double memoryMb,
      double processMb,
      int k) {
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("rows", rows);
    row.put("option", option);
    row.put("setting", setting);
    row.put("recall@" + k + " (ties)", recall);
    row.put("p50 ms", p50);
    row.put("p95 ms", p95);
    row.put("load or build s", buildS);
    row.put("data and index MB", memoryMb);
    row.put("process MB", processMb < 0 ? "-" : processMb);
    System.err.println(row);
    return row;
  }

  private static List<Integer> ids(List<Hit> hits) {
    List<Integer> ids = new ArrayList<>(hits.size());
    for (Hit h : hits) {
      ids.add(Integer.parseInt(h.id()));
    }
    return ids;
  }

  private static long directoryBytes(Path dir) throws IOException {
    try (Stream<Path> files = Files.walk(dir)) {
      long total = 0;
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        total += Files.size(f);
      }
      return total;
    }
  }
}

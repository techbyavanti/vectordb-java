package dev.vectordb.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vectordb.eval.BeirDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Report;
import dev.vectordb.eval.VecsIO;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Load test of the HTTP service (plan Phase 3 item 8, ADR-0009). Starts the server JAR as a child
 * process, loads BEIR FiQA (text and BGE embeddings) over HTTP, then runs closed-loop clients for
 * each search mode and client count. The server runs twice on the same data, with platform threads
 * and with virtual threads, in the same run (lesson L20).
 *
 * <pre>
 * java -Xmx4g -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.LoadTestReport \
 *     --server-jar vectordb-server/target/vectordb-server-0.5.0-SNAPSHOT.jar --dataset fiqa
 * </pre>
 *
 * <p>A command-line program. Its client threads share only thread-safe objects.
 */
public final class LoadTestReport {

  private static final String COLLECTION = "load";
  private static final int UPSERT_BATCH = 500;
  private static final List<String> MODES = List.of("vector", "keyword", "hybrid");

  private static final ObjectMapper JSON = new ObjectMapper();

  private LoadTestReport() {}

  /** One query of the dataset: its vector and its text. */
  @SuppressWarnings("ArrayRecordComponent") // read-only after loading; never compared
  private record Query(float[] vector, String text) {}

  /** The measured result of one load point. */
  @SuppressWarnings("ArrayRecordComponent") // owned by the caller; never compared
  private record Point(double qps, double[] latencies, long errors) {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path serverJar = Path.of(Objects.requireNonNull(opt.get("server-jar"), "--server-jar"));
    Path beir = Path.of(opt.getOrDefault("data", "data")).resolve("beir");
    String dataset = opt.getOrDefault("dataset", "fiqa");
    String model = opt.getOrDefault("model", "bge-base-en-v1.5");
    int[] clients =
        Arrays.stream(opt.getOrDefault("clients", "1,4,16,64").split(","))
            .mapToInt(Integer::parseInt)
            .toArray();
    Duration warmup = Duration.ofSeconds(Long.parseLong(opt.getOrDefault("warmup-s", "5")));
    Duration measure = Duration.ofSeconds(Long.parseLong(opt.getOrDefault("measure-s", "20")));
    int k = Integer.parseInt(opt.getOrDefault("k", "10"));
    Path work = Path.of(opt.getOrDefault("work", "target/load-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    System.err.println("dataset " + dataset + ": loading");
    Path dir = beir.resolve(dataset);
    Path emb = dir.resolve("emb-" + model);
    BeirDataset d = BeirDataset.load(dir, "test");
    FloatMatrix docs = VecsIO.readFvecs(emb.resolve("corpus.fvecs"));
    List<String> docIds = Files.readAllLines(emb.resolve("corpus_ids.txt"));
    FloatMatrix qvecs = VecsIO.readFvecs(emb.resolve("queries.fvecs"));
    List<String> qids = Files.readAllLines(emb.resolve("query_ids.txt"));
    List<Query> queries = new ArrayList<>();
    for (int i = 0; i < qids.size(); i++) {
      String text = d.queries().get(qids.get(i));
      if (text != null) {
        queries.add(new Query(qvecs.row(i), text));
      }
    }

    Report report =
        new Report("HTTP load test: search throughput and latency")
            .param(
                "dataset",
                "BEIR " + dataset + " (" + docs.rows() + " documents, BAAI/" + model + ")")
            .param("dim", docs.dim())
            .param("k", k)
            .param("queries (cycled)", queries.size())
            .param("warmup s", warmup.toSeconds())
            .param("measure s", measure.toSeconds())
            .param("server heap", "-Xmx4g")
            .note(
                "Closed loop: each client sends its next request when the previous response"
                    + " arrives. Client and server run on the same machine and share its CPUs.")
            .note(
                "The server runs twice on the same data directory: Tomcat platform threads, then"
                    + " virtual threads (spring.threads.virtual.enabled), in the same run.")
            .note("Search is exact (collections of this size have no graphs, ADR-0004).");

    Path data = work.resolve("data");
    BenchCli.deleteTree(work);
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    for (boolean virtual : new boolean[] {false, true}) {
      String threads = virtual ? "virtual" : "platform";
      int port = freePort();
      System.err.println("server (" + threads + " threads) on port " + port);
      Process server = startServer(serverJar, data, port, virtual, work.resolve(threads + ".log"));
      try {
        URI base = URI.create("http://localhost:" + port);
        waitUntilReady(http, base);
        if (!virtual) {
          Map<String, Object> ingest = load(http, base, d, docs, docIds);
          ingest.put("threads", threads);
          report.row(ingest);
        }
        for (String mode : MODES) {
          for (int c : clients) {
            Point p = run(http, base, mode, queries, k, c, warmup, measure);
            Arrays.sort(p.latencies());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("threads", threads);
            row.put("operation", "search " + mode);
            row.put("clients", c);
            row.put("QPS", p.qps());
            row.put("p50 ms", BaselineReport.pct(p.latencies(), 0.50));
            row.put("p95 ms", BaselineReport.pct(p.latencies(), 0.95));
            row.put("p99 ms", BaselineReport.pct(p.latencies(), 0.99));
            row.put("errors", p.errors());
            System.err.println(row);
            report.row(row);
          }
        }
      } finally {
        server.destroy(); // SIGTERM: graceful shutdown flushes the collection
        server.waitFor();
      }
    }
    report.write(out, "load-test");
    System.err.println("wrote " + out.resolve("load-test.md"));
  }

  private static Process startServer(Path jar, Path data, int port, boolean virtual, Path log)
      throws IOException {
    Files.createDirectories(log.getParent());
    return new ProcessBuilder(
            "java",
            "-Xmx4g",
            "--enable-native-access=ALL-UNNAMED",
            "--add-modules",
            "jdk.incubator.vector",
            "-jar",
            jar.toString(),
            "--server.port=" + port,
            "--vectordb.data-dir=" + data.toAbsolutePath(),
            "--spring.threads.virtual.enabled=" + virtual,
            "--logging.structured.format.console=")
        .redirectErrorStream(true)
        .redirectOutput(log.toFile())
        .start();
  }

  private static void waitUntilReady(HttpClient http, URI base) throws InterruptedException {
    HttpRequest ready = HttpRequest.newBuilder(base.resolve("/actuator/health/readiness")).build();
    IOException last = null;
    for (int i = 0; i < 240; i++) {
      try {
        if (http.send(ready, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
          return;
        }
      } catch (IOException notYetListening) {
        last = notYetListening; // reported below if the server never becomes ready
      }
      Thread.sleep(500);
    }
    throw new IllegalStateException("server did not become ready at " + base, last);
  }

  /** Creates the collection and upserts every document in batches; returns the ingest row. */
  private static Map<String, Object> load(
      HttpClient http, URI base, BeirDataset d, FloatMatrix docs, List<String> ids)
      throws IOException, InterruptedException {
    send(
        http,
        put(base, "/v1/collections/" + COLLECTION, Map.of("dim", docs.dim(), "metric", "cosine")),
        201);
    long start = System.nanoTime();
    for (int from = 0; from < docs.rows(); from += UPSERT_BATCH) {
      List<Map<String, Object>> batch = new ArrayList<>();
      for (int i = from; i < Math.min(docs.rows(), from + UPSERT_BATCH); i++) {
        BeirDataset.Doc doc = Objects.requireNonNull(d.corpus().get(ids.get(i)), ids.get(i));
        batch.add(Map.of("id", ids.get(i), "vector", docs.row(i), "text", doc.fullText()));
      }
      send(
          http,
          put(base, "/v1/collections/" + COLLECTION + "/records", Map.of("records", batch)),
          200);
    }
    double seconds = (System.nanoTime() - start) / 1e9;
    send(http, post(base, "/v1/collections/" + COLLECTION + "/flush", Map.of()), 204);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("operation", "upsert (batches of " + UPSERT_BATCH + ")");
    row.put("clients", 1);
    row.put("records/s", docs.rows() / seconds);
    row.put("seconds", seconds);
    System.err.println(row);
    return row;
  }

  /** Closed-loop clients for {@code warmup}, then measured for {@code measure}. */
  private static Point run(
      HttpClient http,
      URI base,
      String mode,
      List<Query> queries,
      int k,
      int clients,
      Duration warmup,
      Duration measure)
      throws Exception {
    URI uri = base.resolve("/v1/collections/" + COLLECTION + "/search");
    long measureFrom = System.nanoTime() + warmup.toNanos();
    long end = measureFrom + measure.toNanos();
    AtomicLong errors = new AtomicLong();
    List<Future<List<Double>>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int c = 0; c < clients; c++) {
        int first = c;
        results.add(
            pool.submit(() -> {
              List<Double> latencies = new ArrayList<>();
              for (int i = first; System.nanoTime() < end; i += clients) {
                Query q = queries.get(i % queries.size());
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("mode", mode);
                body.put("k", k);
                body.put("vector", q.vector());
                body.put("text", q.text());
                HttpRequest r =
                    HttpRequest.newBuilder(uri)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                        .build();
                long s = System.nanoTime();
                int status = http.send(r, HttpResponse.BodyHandlers.discarding()).statusCode();
                long e = System.nanoTime();
                if (s >= measureFrom && e <= end) {
                  if (status == 200) {
                    latencies.add((e - s) / 1e6);
                  } else {
                    errors.incrementAndGet();
                  }
                }
              }
              return latencies;
            }));
      }
    }
    List<Double> all = new ArrayList<>();
    for (Future<List<Double>> f : results) {
      all.addAll(f.get());
    }
    double[] lat = all.stream().mapToDouble(Double::doubleValue).toArray();
    return new Point(lat.length / (measure.toNanos() / 1e9), lat, errors.get());
  }

  private static HttpRequest put(URI base, String path, Object body) throws IOException {
    return json(base, path)
        .PUT(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
        .build();
  }

  private static HttpRequest post(URI base, String path, Object body) throws IOException {
    return json(base, path)
        .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
        .build();
  }

  private static HttpRequest.Builder json(URI base, String path) {
    return HttpRequest.newBuilder(base.resolve(path)).header("Content-Type", "application/json");
  }

  private static void send(HttpClient http, HttpRequest request, int expected)
      throws IOException, InterruptedException {
    HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != expected) {
      throw new IOException(
          request.method() + " " + request.uri() + ": " + r.statusCode() + " " + r.body());
    }
  }

  private static int freePort() throws IOException {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }
}

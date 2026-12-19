package dev.vectordb.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The server JAR as a child process of a report, and the HTTP calls that the reports make ({@link
 * LoadTestReport}, {@link NoDatabaseReport}). Stateless and thread-safe.
 */
final class BenchServer {

  static final ObjectMapper JSON = new ObjectMapper();

  private BenchServer() {}

  /**
   * Starts the server JAR on {@code port} with the collections in {@code data}, with 4 GiB of heap
   * and the JVM flags of {@code scripts/run.sh}. The output goes to {@code log}.
   *
   * @param extraArgs more Spring Boot arguments, such as {@code --spring.threads.virtual.enabled}
   */
  static Process start(Path jar, Path data, int port, List<String> extraArgs, Path log)
      throws IOException {
    Files.createDirectories(log.getParent());
    List<String> command = new ArrayList<>();
    command.addAll(
        List.of(
            "java",
            "-Xmx4g",
            "--enable-native-access=ALL-UNNAMED",
            "--add-modules",
            "jdk.incubator.vector",
            "-jar",
            jar.toString(),
            "--server.port=" + port,
            "--vectordb.data-dir=" + data.toAbsolutePath(),
            "--logging.structured.format.console="));
    command.addAll(extraArgs);
    return new ProcessBuilder(command)
        .redirectErrorStream(true)
        .redirectOutput(log.toFile())
        .start();
  }

  /** Waits until the readiness endpoint answers 200, at most 120 s. */
  static void waitUntilReady(HttpClient http, URI base) throws InterruptedException {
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

  /** Stops the server with SIGTERM (a graceful shutdown flushes the collections) and waits. */
  static void stop(Process server) throws InterruptedException {
    server.destroy();
    server.waitFor();
  }

  /** The resident memory of {@code process} in MB, from {@code ps}, or -1 when it is not known. */
  static double residentMb(Process process) throws IOException, InterruptedException {
    Process ps = new ProcessBuilder("ps", "-o", "rss=", "-p", Long.toString(process.pid())).start();
    String out = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
    ps.waitFor();
    return out.isEmpty() ? -1 : Long.parseLong(out) / 1024.0;
  }

  static HttpRequest put(URI base, String path, Object body) throws IOException {
    return json(base, path)
        .PUT(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
        .build();
  }

  static HttpRequest post(URI base, String path, Object body) throws IOException {
    return json(base, path)
        .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
        .build();
  }

  private static HttpRequest.Builder json(URI base, String path) {
    return HttpRequest.newBuilder(base.resolve(path)).header("Content-Type", "application/json");
  }

  /** Sends {@code request} and returns the body; fails unless the status is {@code expected}. */
  static String send(HttpClient http, HttpRequest request, int expected)
      throws IOException, InterruptedException {
    HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != expected) {
      throw new IOException(
          request.method() + " " + request.uri() + ": " + r.statusCode() + " " + r.body());
    }
    return r.body();
  }

  /** A free local port. */
  static int freePort() throws IOException {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }
}

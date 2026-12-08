package dev.vectordb.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A benchmark or evaluation report written as JSON (for tools) and Markdown (for people) under
 * {@code benchmarks/reports/}. Every report records its environment.
 *
 * <p>Not thread-safe: one thread builds and writes a report.
 */
public final class Report {

  private final String title;
  private final Map<String, Object> params = new LinkedHashMap<>();
  private final List<Map<String, Object>> rows = new ArrayList<>();
  private final List<String> notes = new ArrayList<>();

  public Report(String title) {
    this.title = title;
  }

  public Report param(String key, Object value) {
    params.put(key, value);
    return this;
  }

  /** Adds a result row. All rows should use the same keys, in the same order. */
  public Report row(Map<String, Object> row) {
    rows.add(new LinkedHashMap<>(row));
    return this;
  }

  public Report note(String note) {
    notes.add(note);
    return this;
  }

  /** The JVM, OS, and hardware the report was produced on. */
  public static Map<String, Object> environment() {
    Map<String, Object> env = new LinkedHashMap<>();
    env.put("java.version", System.getProperty("java.version"));
    env.put(
        "java.vm",
        System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version"));
    env.put(
        "os",
        System.getProperty("os.name")
            + " "
            + System.getProperty("os.version")
            + " "
            + System.getProperty("os.arch"));
    env.put("cpus", Runtime.getRuntime().availableProcessors());
    env.put("max_heap_mb", Runtime.getRuntime().maxMemory() / (1024 * 1024));
    env.put("jvm_args", ManagementFactory.getRuntimeMXBean().getInputArguments());
    return env;
  }

  /** Writes {@code <dir>/<baseName>.json} and {@code <dir>/<baseName>.md}. */
  public void write(Path dir, String baseName) throws IOException {
    Files.createDirectories(dir);
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("title", title);
    doc.put("generated", Instant.now().toString());
    doc.put("environment", environment());
    doc.put("params", params);
    doc.put("results", rows);
    doc.put("notes", notes);
    new ObjectMapper()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .writeValue(dir.resolve(baseName + ".json").toFile(), doc);
    Files.writeString(dir.resolve(baseName + ".md"), markdown(doc), StandardCharsets.UTF_8);
  }

  private String markdown(Map<String, Object> doc) {
    StringBuilder sb = new StringBuilder();
    sb.append("# ").append(title).append("\n\n");
    sb.append("Generated: ").append(doc.get("generated")).append("\n\n");
    sb.append("## Environment\n\n");
    environment().forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append('\n'));
    if (!params.isEmpty()) {
      sb.append("\n## Parameters\n\n");
      params.forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append('\n'));
    }
    if (!rows.isEmpty()) {
      sb.append("\n## Results\n\n");
      List<String> cols = new ArrayList<>(rows.get(0).keySet());
      sb.append("| ").append(String.join(" | ", cols)).append(" |\n");
      sb.append("|").append("---|".repeat(cols.size())).append('\n');
      for (Map<String, Object> r : rows) {
        sb.append("| ");
        for (String c : cols) {
          sb.append(format(r.get(c))).append(" | ");
        }
        sb.setLength(sb.length() - 1);
        sb.append('\n');
      }
    }
    if (!notes.isEmpty()) {
      sb.append("\n## Notes\n\n");
      notes.forEach(n -> sb.append("- ").append(n).append('\n'));
    }
    return sb.toString();
  }

  private static String format(@Nullable Object v) {
    if (v instanceof Double d) {
      return String.format(Locale.ROOT, "%.4f", d);
    }
    if (v instanceof Float f) {
      return String.format(Locale.ROOT, "%.4f", f);
    }
    return String.valueOf(v);
  }
}

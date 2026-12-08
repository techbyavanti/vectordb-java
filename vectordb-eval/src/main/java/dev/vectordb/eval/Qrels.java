package dev.vectordb.eval;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Relevance judgments: query ID to (document ID to graded relevance). A relevance of 0 or less
 * means "judged not relevant".
 *
 * <p>Immutable and thread-safe.
 */
public final class Qrels {

  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  private final Map<String, Map<String, Integer>> byQuery;

  public Qrels(Map<String, Map<String, Integer>> byQuery) {
    Map<String, Map<String, Integer>> copy = new LinkedHashMap<>();
    byQuery.forEach(
        (q, docs) -> copy.put(q, Collections.unmodifiableMap(new LinkedHashMap<>(docs))));
    this.byQuery = Collections.unmodifiableMap(copy);
  }

  public Map<String, Map<String, Integer>> asMap() {
    return byQuery;
  }

  /** Judgments for one query, or an empty map. */
  public Map<String, Integer> forQuery(String queryId) {
    return byQuery.getOrDefault(queryId, Map.of());
  }

  /**
   * Reads BEIR ({@code query-id corpus-id score}, tab-separated, one header line) or TREC ({@code
   * qid iter docid rel}, whitespace-separated, no header) format. The format is detected per line
   * by its column count.
   */
  public static Qrels read(Path file) throws IOException {
    Map<String, Map<String, Integer>> m = new LinkedHashMap<>();
    try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      String line;
      int lineNo = 0;
      while ((line = r.readLine()) != null) {
        lineNo++;
        line = line.strip();
        if (line.isEmpty()) {
          continue;
        }
        String[] f = WHITESPACE.split(line, -1);
        if (lineNo == 1 && f[0].equals("query-id")) {
          continue; // BEIR header
        }
        String q;
        String d;
        String rel;
        if (f.length == 3) {
          q = f[0];
          d = f[1];
          rel = f[2];
        } else if (f.length == 4) {
          q = f[0];
          d = f[2];
          rel = f[3];
        } else {
          throw new IOException(file + ":" + lineNo + ": expected 3 or 4 columns");
        }
        int value;
        try {
          value = Integer.parseInt(rel);
        } catch (NumberFormatException e) {
          throw new IOException(file + ":" + lineNo + ": relevance is not an integer: " + rel, e);
        }
        m.computeIfAbsent(q, k -> new LinkedHashMap<>()).put(d, value);
      }
    }
    return new Qrels(m);
  }
}

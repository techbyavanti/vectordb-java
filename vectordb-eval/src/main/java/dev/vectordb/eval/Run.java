package dev.vectordb.eval;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A retrieval run: for each query, scored documents. {@link #ranked(String)} orders them the way
 * {@code trec_eval} does: score descending, then document ID descending (string order) for ties.
 * Ranks in the input file are ignored, as in {@code trec_eval}.
 *
 * <p>Immutable and thread-safe.
 */
public final class Run {

  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  /** One scored document. */
  public record Entry(String docId, double score) {}

  /** trec_eval order: higher score first; ties broken by larger doc ID first. */
  public static final Comparator<Entry> TREC_ORDER =
      Comparator.comparingDouble(Entry::score)
          .reversed()
          .thenComparing(Entry::docId, Comparator.reverseOrder());

  private final Map<String, List<Entry>> byQuery;

  public Run(Map<String, List<Entry>> byQuery) {
    Map<String, List<Entry>> copy = new LinkedHashMap<>();
    byQuery.forEach((q, list) -> {
      List<Entry> sorted = new ArrayList<>(list);
      sorted.sort(TREC_ORDER);
      copy.put(q, Collections.unmodifiableList(sorted));
    });
    this.byQuery = Collections.unmodifiableMap(copy);
  }

  /**
   * Builds a run from ranked ID lists (best first). Scores are assigned as {@code size - index}, so
   * the given order is kept.
   */
  public static Run fromRankedIds(Map<String, List<String>> ranked) {
    Map<String, List<Entry>> m = new LinkedHashMap<>();
    ranked.forEach((q, ids) -> {
      List<Entry> list = new ArrayList<>(ids.size());
      for (int i = 0; i < ids.size(); i++) {
        list.add(new Entry(ids.get(i), ids.size() - i));
      }
      m.put(q, list);
    });
    return new Run(m);
  }

  public Iterable<String> queryIds() {
    return byQuery.keySet();
  }

  public boolean contains(String queryId) {
    return byQuery.containsKey(queryId);
  }

  /** Documents for one query in trec_eval order, or an empty list. */
  public List<Entry> ranked(String queryId) {
    return byQuery.getOrDefault(queryId, List.of());
  }

  /** Reads TREC run format: {@code qid Q0 docid rank score tag}. */
  public static Run read(Path file) throws IOException {
    Map<String, List<Entry>> m = new LinkedHashMap<>();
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
        if (f.length < 5) {
          throw new IOException(file + ":" + lineNo + ": expected at least 5 columns");
        }
        double score;
        try {
          score = Double.parseDouble(f[4]);
        } catch (NumberFormatException e) {
          throw new IOException(file + ":" + lineNo + ": score is not a number: " + f[4], e);
        }
        m.computeIfAbsent(f[0], k -> new ArrayList<>()).add(new Entry(f[2], score));
      }
    }
    return new Run(m);
  }

  /** Writes TREC run format with the given tag. */
  public void write(Path file, String tag) throws IOException {
    try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      for (Map.Entry<String, List<Entry>> e : byQuery.entrySet()) {
        int rank = 1;
        for (Entry d : e.getValue()) {
          w.write(e.getKey() + " Q0 " + d.docId() + " " + rank++ + " " + d.score() + " " + tag);
          w.newLine();
        }
      }
    }
  }
}

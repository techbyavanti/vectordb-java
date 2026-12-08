package dev.vectordb.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A BEIR dataset directory: {@code corpus.jsonl}, {@code queries.jsonl}, and {@code
 * qrels/<split>.tsv}. Only queries that have judgments in the split are kept.
 *
 * <p>Thread-safe when no thread changes the maps it holds.
 */
public record BeirDataset(
    String name, Map<String, Doc> corpus, Map<String, String> queries, Qrels qrels) {

  /** One corpus document. */
  public record Doc(String title, String text) {
    /** Title and text joined by a space, the usual BEIR document text for BM25. */
    public String fullText() {
      return title.isEmpty() ? text : title + " " + text;
    }
  }

  public static BeirDataset load(Path dir, String split) throws IOException {
    ObjectMapper json = new ObjectMapper();
    Qrels qrels = Qrels.read(dir.resolve("qrels").resolve(split + ".tsv"));

    Map<String, Doc> corpus = new LinkedHashMap<>();
    forEachLine(
        dir.resolve("corpus.jsonl"),
        json,
        n ->
            corpus.put(
                n.path("_id").asText(),
                new Doc(n.path("title").asText(""), n.path("text").asText(""))));

    Map<String, String> queries = new LinkedHashMap<>();
    forEachLine(
        dir.resolve("queries.jsonl"),
        json,
        n -> {
          String id = n.path("_id").asText();
          if (qrels.asMap().containsKey(id)) {
            queries.put(id, n.path("text").asText(""));
          }
        });
    return new BeirDataset(dir.getFileName().toString(), corpus, queries, qrels);
  }

  private interface LineHandler {
    void accept(JsonNode node);
  }

  private static void forEachLine(Path file, ObjectMapper json, LineHandler h) throws IOException {
    try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      String line;
      while ((line = r.readLine()) != null) {
        if (!line.isBlank()) {
          h.accept(json.readTree(line));
        }
      }
    }
  }
}

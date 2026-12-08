package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Metric;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.BeirDataset;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
import dev.vectordb.eval.Run;
import dev.vectordb.storage.KeywordReader;
import dev.vectordb.storage.TermPruning;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keyword search with and without leaving out common terms (plan Phase 4 item 2, ADR-0006): latency
 * and retrieval quality on BEIR, both modes on the same index and queries, alternating per query
 * (lesson L20).
 *
 * <pre>
 * java -Xmx4g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.KeywordPruningReport --datasets scifact,nfcorpus,fiqa
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class KeywordPruningReport {

  private static final int DEPTH = 100;

  /** The keyword query of v0.3.0: every term, sorted by {@code bm25()} after the join. */
  private static final String V030_QUERY =
      "SELECT r.id, -bm25(records_fts), r.metadata FROM records_fts"
          + " JOIN records r ON r.key = records_fts.rowid"
          + " WHERE records_fts MATCH ? ORDER BY bm25(records_fts)";

  private KeywordPruningReport() {}

  /** Runs the v0.3.0 query; returns the best time of the rounds and records the ranking. */
  private static double timeV030(
      PreparedStatement old,
      String query,
      int rounds,
      Map<String, List<String>> ranked,
      String queryId)
      throws SQLException {
    String match = v030Match(query);
    double best = Double.MAX_VALUE;
    List<String> ids = new ArrayList<>();
    for (int r = 0; r < rounds; r++) {
      ids = new ArrayList<>();
      long s = System.nanoTime();
      if (!match.isEmpty()) {
        old.setString(1, match);
        try (ResultSet rs = old.executeQuery()) {
          while (ids.size() < DEPTH && rs.next()) {
            ids.add(rs.getString(1));
          }
        }
      }
      best = Math.min(best, (System.nanoTime() - s) / 1e6);
    }
    ranked.put(queryId, ids);
    return best;
  }

  /** The v0.3.0 match expression: every term quoted, joined with OR. */
  private static String v030Match(String text) {
    StringBuilder q = new StringBuilder();
    StringBuilder term = new StringBuilder();
    text.codePoints()
        .forEach(cp -> {
          if (Character.isLetterOrDigit(cp)) {
            term.appendCodePoint(cp);
          } else {
            appendTerm(q, term);
          }
        });
    appendTerm(q, term);
    return q.toString();
  }

  private static void appendTerm(StringBuilder q, StringBuilder term) {
    if (term.isEmpty()) {
      return;
    }
    if (!q.isEmpty()) {
      q.append(" OR ");
    }
    q.append('"').append(term.toString().replace("\"", "\"\"")).append('"');
    term.setLength(0);
  }

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path beir = Path.of(opt.getOrDefault("data", "data")).resolve("beir");
    List<String> names = List.of(opt.getOrDefault("datasets", "scifact").split(","));
    int rounds = Integer.parseInt(opt.getOrDefault("rounds", "3"));
    Path work = Path.of(opt.getOrDefault("work", "target/keyword-pruning-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Keyword search: common terms left out or kept")
            .param("result depth", DEPTH)
            .param("rounds per query and mode", rounds)
            .param("tokenizer", "FTS5 unicode61, diacritics removed")
            .note(
                "COMMON_TERMS leaves out the query terms that are in at least half of the records,"
                    + " when another term stays (FTS5 gives them an IDF of 1e-6). NONE keeps every"
                    + " term. Both run on the same read-only connection, alternating per query;"
                    + " latency is the best of the rounds, so the page cache is warm.")
            .note("The term counts are cached per connection until the next commit.");

    for (String name : names) {
      System.err.println("dataset " + name + ": loading");
      BeirDataset d = BeirDataset.load(beir.resolve(name), "test");
      Path dir = work.resolve(name);
      BenchCli.deleteTree(dir);
      try (DurableCollection c =
          DurableCollection.open(dir, 1, Metric.DOT, CollectionOptions.defaults())) {
        List<VectorRecord> batch = new ArrayList<>(1000);
        for (Map.Entry<String, BeirDataset.Doc> e : d.corpus().entrySet()) {
          batch.add(
              new VectorRecord(e.getKey(), new float[] {1f}, Map.of(), e.getValue().fullText()));
          if (batch.size() == 1000) {
            c.upsert(batch);
            batch.clear();
          }
        }
        c.upsert(batch);
        c.flush();
        c.compact();
      }
      TermPruning[] modes = TermPruning.values();
      List<Map<String, List<String>>> ranked = new ArrayList<>();
      double[][] latency = new double[modes.length][d.queries().size()];
      for (int m = 0; m < modes.length; m++) {
        ranked.add(new LinkedHashMap<>());
      }
      double[] v030 = new double[d.queries().size()];
      Map<String, List<String>> v030Ranked = new LinkedHashMap<>();
      try (KeywordReader reader = KeywordReader.open(dir.resolve("collection.db"), 1);
          Connection jdbc =
              DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("collection.db"));
          PreparedStatement old = jdbc.prepareStatement(V030_QUERY)) {
        int qi = 0;
        for (Map.Entry<String, String> q : d.queries().entrySet()) {
          for (int mode = 0; mode < modes.length; mode++) {
            TermPruning p = modes[mode];
            double best = Double.MAX_VALUE;
            List<KeywordReader.KeywordHit> hits = List.of();
            for (int r = 0; r < rounds; r++) {
              long s = System.nanoTime();
              hits = reader.keyword(q.getValue(), DEPTH, m -> true, p);
              best = Math.min(best, (System.nanoTime() - s) / 1e6);
            }
            latency[mode][qi] = best;
            if (p == TermPruning.NONE) {
              v030[qi] = timeV030(old, q.getValue(), rounds, v030Ranked, q.getKey());
            }
            ranked
                .get(mode)
                .put(q.getKey(), hits.stream().map(KeywordReader.KeywordHit::id).toList());
          }
          qi++;
        }
      }
      for (int m = 0; m < modes.length; m++) {
        TermPruning p = modes[m];
        Metrics.Evaluation e = Metrics.evaluate(Run.fromRankedIds(ranked.get(m)), d.qrels());
        double[] lat = latency[m];
        Arrays.sort(lat);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dataset", name);
        row.put("documents", d.corpus().size());
        row.put("queries", e.queries());
        row.put("pruning", p.name());
        row.put("nDCG@10", e.mean().get("ndcg_cut_10"));
        row.put("recall@100", e.mean().get("recall_100"));
        row.put("p50 ms", BaselineReport.pct(lat, 0.50));
        row.put("p95 ms", BaselineReport.pct(lat, 0.95));
        System.err.println(row);
        report.row(row);
      }
      Metrics.Evaluation e = Metrics.evaluate(Run.fromRankedIds(v030Ranked), d.qrels());
      Arrays.sort(v030);
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("dataset", name);
      row.put("documents", d.corpus().size());
      row.put("queries", e.queries());
      row.put("pruning", "v0.3.0 query");
      row.put("nDCG@10", e.mean().get("ndcg_cut_10"));
      row.put("recall@100", e.mean().get("recall_100"));
      row.put("p50 ms", BaselineReport.pct(v030, 0.50));
      row.put("p95 ms", BaselineReport.pct(v030, 0.95));
      System.err.println(row);
      report.row(row);
      BenchCli.deleteTree(dir);
    }
    report.write(out, "keyword-pruning");
    System.err.println("wrote " + out.resolve("keyword-pruning.md"));
  }
}

package dev.vectordb.bench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.FusionOptions;
import dev.vectordb.Hit;
import dev.vectordb.HnswOptions;
import dev.vectordb.Metric;
import dev.vectordb.Rrf;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.BeirDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Qrels;
import dev.vectordb.eval.Report;
import dev.vectordb.eval.Run;
import dev.vectordb.eval.VecsIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Retrieval quality of the three query modes on BEIR (ADR-0006, plan Phase 2 item 6): nDCG@10 and
 * recall@100 for vector, keyword (BM25), and hybrid (RRF) search, with a sweep of the RRF constant
 * and of the candidates per list. Embeddings come from {@code scripts/eval/embed_beir.py}.
 *
 * <pre>
 * java -Xmx8g --enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector \
 *     -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.HybridReport --datasets scifact,nfcorpus,fiqa
 * </pre>
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class HybridReport {

  private static final int DEPTH = 100;
  private static final String ALL = "all";
  private static final FusionOptions DEF = FusionOptions.DEFAULT;
  private static final int[] RRF_K = {10, 30, 60, 100};
  private static final int[] CANDIDATES = {100, 200, 400};

  /** Keyword-list weights for the weighted sweep; the vector list has weight 1. */
  private static final double[] KEYWORD_WEIGHTS = {0.2, 0.4, 0.6, 0.8};

  private HybridReport() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opt = BenchCli.parse(args);
    Path beir = Path.of(opt.getOrDefault("data", "data")).resolve("beir");
    List<String> names = List.of(opt.getOrDefault("datasets", "scifact").split(","));
    String model = opt.getOrDefault("model", "bge-base-en-v1.5");
    Path work = Path.of(opt.getOrDefault("work", "target/hybrid-work"));
    Path out = Path.of(opt.getOrDefault("out", "benchmarks/reports"));

    Report report =
        new Report("Hybrid search on BEIR: vector, keyword (BM25), and RRF")
            .param("embedding model", "BAAI/" + model + " (fastembed, scripts/eval/embed_beir.py)")
            .param("split", "test")
            .param("result depth", DEPTH)
            .param("vector search", "exact (graphs off), cosine")
            .param("keyword search", "FTS5 bm25(), unicode61, diacritics removed, no stemming")
            .note(
                "Each document is one record: the embedding of 'title text', and the same text"
                    + " for the keyword index. Queries are evaluated with the project's metrics"
                    + " (checked against pytrec_eval, lesson L2).")
            .note(
                "hybrid = Reciprocal Rank Fusion of the top candidateK of each list; the final"
                    + " list has 100 results, so candidateK starts at 100. The vector list has"
                    + " weight 1; 'keyword weight' scales the keyword list (Elasticsearch and"
                    + " Qdrant weighted RRF).")
            .note(
                "All settings are measured on the test queries, so the best row of each dataset"
                    + " is optimistic. A default must be good on every dataset.")
            .note(
                "Vector search is exact, so the numbers measure the query modes, not HNSW"
                    + " recall.");

    for (String name : names) {
      Path dir = beir.resolve(name);
      Path emb = dir.resolve("emb-" + model);
      System.err.println("dataset " + name + ": loading");
      BeirDataset d = BeirDataset.load(dir, "test");
      FloatMatrix docs = VecsIO.readFvecs(emb.resolve("corpus.fvecs"));
      List<String> docIds = Files.readAllLines(emb.resolve("corpus_ids.txt"));
      FloatMatrix qvecs = VecsIO.readFvecs(emb.resolve("queries.fvecs"));
      List<String> qids = Files.readAllLines(emb.resolve("query_ids.txt"));
      Map<String, Integer> qrow = new HashMap<>();
      for (int i = 0; i < qids.size(); i++) {
        qrow.put(qids.get(i), i);
      }

      Path col = work.resolve(name);
      BenchCli.deleteTree(col);
      CollectionOptions o = CollectionOptions.defaults().withHnsw(HnswOptions.OFF);
      try (DurableCollection c = DurableCollection.open(col, docs.dim(), Metric.COSINE, o)) {
        List<VectorRecord> batch = new ArrayList<>(1000);
        for (int i = 0; i < docs.rows(); i++) {
          String id = docIds.get(i);
          BeirDataset.Doc doc = Objects.requireNonNull(d.corpus().get(id), id);
          batch.add(new VectorRecord(id, docs.row(i), Map.of(), doc.fullText()));
          if (batch.size() == 1000) {
            c.upsert(batch);
            batch.clear();
          }
        }
        c.upsert(batch);
        c.flush();

        Map<String, List<Hit>> vector = new LinkedHashMap<>();
        Map<String, List<Hit>> keyword = new LinkedHashMap<>();
        double[] vlat = new double[d.queries().size()];
        double[] klat = new double[d.queries().size()];
        int qi = 0;
        for (Map.Entry<String, String> q : d.queries().entrySet()) {
          float[] qv = qvecs.row(Objects.requireNonNull(qrow.get(q.getKey()), q.getKey()));
          long s = System.nanoTime();
          vector.put(q.getKey(), c.search(qv, Arrays.stream(CANDIDATES).max().orElseThrow(), null));
          vlat[qi] = (System.nanoTime() - s) / 1e6;
          s = System.nanoTime();
          keyword.put(
              q.getKey(),
              c.searchKeyword(q.getValue(), Arrays.stream(CANDIDATES).max().orElseThrow(), null));
          klat[qi++] = (System.nanoTime() - s) / 1e6;
        }
        Map<String, List<String>> vtop = top(vector, DEPTH);
        Map<String, List<String>> ktop = top(keyword, DEPTH);
        Map<String, List<String>> hdefault =
            fuse(d, vector, keyword, DEF.rrfK(), DEF.candidateK(), DEF.keywordWeight());
        report.row(row(name, ALL, "vector", "-", "-", "-", vtop, d.qrels(), vlat));
        report.row(row(name, ALL, "keyword", "-", "-", "-", ktop, d.qrels(), klat));
        for (Map.Entry<String, Qrels> t : qrelsByType(dir, d.qrels()).entrySet()) {
          report.row(row(name, t.getKey(), "vector", "-", "-", "-", vtop, t.getValue(), null));
          report.row(row(name, t.getKey(), "keyword", "-", "-", "-", ktop, t.getValue(), null));
          report.row(
              row(
                  name,
                  t.getKey(),
                  "hybrid",
                  DEF.rrfK(),
                  DEF.candidateK(),
                  DEF.keywordWeight(),
                  hdefault,
                  t.getValue(),
                  null));
        }
        for (int rrfK : RRF_K) {
          for (int cand : CANDIDATES) {
            Map<String, List<String>> fused = fuse(d, vector, keyword, rrfK, cand, 1);
            report.row(row(name, ALL, "hybrid", rrfK, cand, 1.0, fused, d.qrels(), null));
          }
        }
        for (int rrfK : new int[] {10, 60}) {
          for (double w : KEYWORD_WEIGHTS) {
            Map<String, List<String>> fused = fuse(d, vector, keyword, rrfK, CANDIDATES[0], w);
            report.row(row(name, ALL, "hybrid", rrfK, CANDIDATES[0], w, fused, d.qrels(), null));
          }
        }
      }
      BenchCli.deleteTree(col);
    }
    report.write(out, "hybrid-beir");
    System.err.println("wrote " + out.resolve("hybrid-beir.md"));
  }

  private static Map<String, List<String>> fuse(
      BeirDataset d,
      Map<String, List<Hit>> vector,
      Map<String, List<Hit>> keyword,
      int rrfK,
      int cand,
      double keywordWeight) {
    Map<String, List<String>> fused = new LinkedHashMap<>();
    for (String q : d.queries().keySet()) {
      List<List<Hit>> lists = List.of(head(vector.get(q), cand), head(keyword.get(q), cand));
      fused.put(q, ids(Rrf.fuse(lists, new double[] {1, keywordWeight}, rrfK, DEPTH)));
    }
    return fused;
  }

  /**
   * Judgments split by the {@code type} in each query's metadata, or an empty map when the queries
   * have no types (the BEIR sets). The hand-built smoke set has types (ADR-0006).
   */
  private static Map<String, Qrels> qrelsByType(Path dir, Qrels all) throws IOException {
    Map<String, Map<String, Map<String, Integer>>> byType = new TreeMap<>();
    ObjectMapper json = new ObjectMapper();
    for (String line : Files.readAllLines(dir.resolve("queries.jsonl"))) {
      if (line.isBlank()) {
        continue;
      }
      JsonNode q = json.readTree(line);
      String type = q.path("metadata").path("type").asText("");
      Map<String, Integer> rels = all.asMap().get(q.path("_id").asText());
      if (!type.isEmpty() && rels != null) {
        byType.computeIfAbsent(type, t -> new LinkedHashMap<>()).put(q.path("_id").asText(), rels);
      }
    }
    Map<String, Qrels> out = new LinkedHashMap<>();
    byType.forEach((t, m) -> out.put(t, new Qrels(m)));
    return out;
  }

  private static Map<String, Object> row(
      String name,
      String queryType,
      String mode,
      Object rrfK,
      Object cand,
      Object keywordWeight,
      Map<String, List<String>> ranked,
      Qrels qrels,
      double @Nullable [] lat) {
    Metrics.Evaluation e = Metrics.evaluate(Run.fromRankedIds(ranked), qrels);
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", name);
    row.put("query type", queryType);
    row.put("queries", e.queries());
    row.put("mode", mode);
    row.put("rrf k", rrfK);
    row.put("candidateK", cand);
    row.put("keyword weight", keywordWeight);
    row.put("nDCG@10", e.mean().get("ndcg_cut_10"));
    row.put("recall@100", e.mean().get("recall_100"));
    if (lat != null) {
      Arrays.sort(lat);
      row.put("p50 ms (depth 400)", BaselineReport.pct(lat, 0.5));
    } else {
      row.put("p50 ms (depth 400)", "-");
    }
    System.err.println(row);
    return row;
  }

  private static Map<String, List<String>> top(Map<String, List<Hit>> hits, int depth) {
    Map<String, List<String>> m = new LinkedHashMap<>();
    hits.forEach((q, h) -> m.put(q, ids(head(h, depth))));
    return m;
  }

  private static List<Hit> head(@Nullable List<Hit> hits, int n) {
    return hits == null ? List.of() : hits.subList(0, Math.min(n, hits.size()));
  }

  private static List<String> ids(List<Hit> hits) {
    return hits.stream().map(Hit::id).toList();
  }
}

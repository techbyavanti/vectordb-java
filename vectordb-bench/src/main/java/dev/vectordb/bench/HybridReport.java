package dev.vectordb.bench;

import dev.vectordb.DurableCollection;
import dev.vectordb.DurableCollection.Hnsw;
import dev.vectordb.DurableCollection.Options;
import dev.vectordb.Hit;
import dev.vectordb.Metric;
import dev.vectordb.Rrf;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.BeirDataset;
import dev.vectordb.eval.FloatMatrix;
import dev.vectordb.eval.Metrics;
import dev.vectordb.eval.Report;
import dev.vectordb.eval.Run;
import dev.vectordb.eval.VecsIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Retrieval quality of the three query modes on BEIR (ADR-0006, plan Phase 2 item 6): nDCG@10 and
 * recall@100 for vector, keyword (BM25), and hybrid (RRF) search, with a sweep of the RRF constant
 * and of the candidates per list. Embeddings come from {@code scripts/eval/embed_beir.py}.
 *
 * <pre>
 * java -Xmx8g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
 *     dev.vectordb.bench.HybridReport --datasets scifact,nfcorpus,fiqa
 * </pre>
 */
public final class HybridReport {

  private static final int DEPTH = 100;
  private static final int[] RRF_K = {10, 30, 60, 100};
  private static final int[] CANDIDATES = {100, 200, 400};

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
                    + " list has 100 results, so candidateK starts at 100.")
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
      Options o = Options.defaults().withHnsw(Hnsw.OFF);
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
        report.row(row(name, "vector", "-", "-", top(vector, DEPTH), d, vlat));
        report.row(row(name, "keyword", "-", "-", top(keyword, DEPTH), d, klat));
        for (int rrfK : RRF_K) {
          for (int cand : CANDIDATES) {
            Map<String, List<String>> fused = new LinkedHashMap<>();
            for (String q : d.queries().keySet()) {
              fused.put(
                  q,
                  ids(
                      Rrf.fuse(
                          List.of(head(vector.get(q), cand), head(keyword.get(q), cand)),
                          rrfK,
                          DEPTH)));
            }
            report.row(row(name, "hybrid", rrfK, cand, fused, d, null));
          }
        }
      }
      BenchCli.deleteTree(col);
    }
    report.write(out, "hybrid-beir");
    System.err.println("wrote " + out.resolve("hybrid-beir.md"));
  }

  private static Map<String, Object> row(
      String name,
      String mode,
      Object rrfK,
      Object cand,
      Map<String, List<String>> ranked,
      BeirDataset d,
      double @Nullable [] lat) {
    Metrics.Evaluation e = Metrics.evaluate(Run.fromRankedIds(ranked), d.qrels());
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("dataset", name);
    row.put("queries", e.queries());
    row.put("mode", mode);
    row.put("rrf k", rrfK);
    row.put("candidateK", cand);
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

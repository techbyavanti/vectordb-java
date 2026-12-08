package dev.vectordb.eval;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ranking metrics with {@code trec_eval} semantics, so results can be checked against {@code
 * trec_eval} / {@code pytrec_eval} (BEIR uses the latter).
 *
 * <ul>
 *   <li>A document is relevant when its judged relevance is at least 1.
 *   <li>nDCG gain is the graded relevance (negative values count as 0). The discount is {@code
 *       log2(rank + 1)} with ranks starting at 1. The ideal ranking uses every judged relevant
 *       document for the query, not only retrieved ones.
 *   <li>Run order is score descending, then document ID descending ({@link Run#TREC_ORDER}).
 *   <li>Means are taken over queries present in both the run and the judgments.
 * </ul>
 *
 * <p>Stateless and thread-safe.
 */
public final class Metrics {

  private Metrics() {}

  /** nDCG at cutoff {@code k} for one query. Returns 0 when the query has no relevant documents. */
  public static double ndcg(List<Run.Entry> ranked, Map<String, Integer> rels, int k) {
    double dcg = 0.0;
    int n = Math.min(k, ranked.size());
    for (int i = 0; i < n; i++) {
      int g = rels.getOrDefault(ranked.get(i).docId(), 0);
      if (g > 0) {
        dcg += g / log2(i + 2);
      }
    }
    int[] ideal =
        rels.values().stream()
            .filter(g -> g > 0)
            .sorted((a, b) -> Integer.compare(b, a))
            .mapToInt(Integer::intValue)
            .toArray();
    double idcg = 0.0;
    for (int i = 0; i < Math.min(k, ideal.length); i++) {
      idcg += ideal[i] / log2(i + 2);
    }
    return idcg == 0.0 ? 0.0 : dcg / idcg;
  }

  /**
   * Reciprocal rank of the first relevant document within the top {@code k}, or 0. Pass {@code
   * Integer.MAX_VALUE} for the uncut {@code trec_eval} measure {@code recip_rank}.
   */
  public static double reciprocalRank(List<Run.Entry> ranked, Map<String, Integer> rels, int k) {
    int n = Math.min(k, ranked.size());
    for (int i = 0; i < n; i++) {
      if (rels.getOrDefault(ranked.get(i).docId(), 0) >= 1) {
        return 1.0 / (i + 1);
      }
    }
    return 0.0;
  }

  /**
   * Fraction of the query's relevant documents found in the top {@code k}. 0 if none are relevant.
   */
  public static double recall(List<Run.Entry> ranked, Map<String, Integer> rels, int k) {
    long total = rels.values().stream().filter(g -> g >= 1).count();
    if (total == 0) {
      return 0.0;
    }
    int n = Math.min(k, ranked.size());
    int found = 0;
    for (int i = 0; i < n; i++) {
      if (rels.getOrDefault(ranked.get(i).docId(), 0) >= 1) {
        found++;
      }
    }
    return (double) found / total;
  }

  /**
   * Nearest-neighbor recall@k: the fraction of the true top {@code k} that appears in the returned
   * top {@code k}. Ties at the k-th distance are not credited (ID-based).
   */
  public static double annRecall(Collection<Integer> returned, int[] trueNeighbors, int k) {
    return annRecallIds(returned, trueNeighbors, k);
  }

  /**
   * Tie-aware nearest-neighbor recall@k, as in ann-benchmarks: a returned item counts when its
   * distance is at most the distance of the true k-th neighbor plus {@code epsilon}. Use this for
   * datasets with duplicate vectors (for example SIFT), where equal-distance items are equally
   * correct.
   *
   * @param returnedDistances distances (lower is better) of the returned top {@code k}
   * @param kthTrueDistance distance of the true k-th nearest neighbor
   */
  public static double annRecallWithTies(
      double[] returnedDistances, double kthTrueDistance, int k, double epsilon) {
    if (k < 1) {
      throw new IllegalArgumentException("k must be at least 1");
    }
    int hit = 0;
    for (int i = 0; i < Math.min(k, returnedDistances.length); i++) {
      if (returnedDistances[i] <= kthTrueDistance + epsilon) {
        hit++;
      }
    }
    return (double) hit / k;
  }

  private static double annRecallIds(Collection<Integer> returned, int[] trueNeighbors, int k) {
    if (k < 1 || trueNeighbors.length < k) {
      throw new IllegalArgumentException(
          "need at least k=" + k + " true neighbors, have " + trueNeighbors.length);
    }
    Set<Integer> truth = new HashSet<>(k * 2);
    for (int i = 0; i < k; i++) {
      truth.add(trueNeighbors[i]);
    }
    int hit = 0;
    int seen = 0;
    for (Integer id : returned) {
      if (seen++ == k) {
        break;
      }
      if (truth.contains(id)) {
        hit++;
      }
    }
    return (double) hit / k;
  }

  /** Per-query and mean values of the standard measures for a run. */
  public record Evaluation(
      Map<String, Map<String, Double>> perQuery, Map<String, Double> mean, int queries) {}

  /**
   * Measure names, matching {@code pytrec_eval}: ndcg_cut_10, recip_rank, recall_100, and MRR@10.
   */
  public static final List<String> MEASURES =
      List.of("ndcg_cut_10", "recip_rank", "mrr_10", "recall_100");

  /** Evaluates {@link #MEASURES} for every query in both the run and the judgments. */
  public static Evaluation evaluate(Run run, Qrels qrels) {
    Map<String, Map<String, Double>> per = new LinkedHashMap<>();
    for (String q : run.queryIds()) {
      Map<String, Integer> rels = qrels.asMap().get(q);
      if (rels == null) {
        continue;
      }
      List<Run.Entry> ranked = run.ranked(q);
      Map<String, Double> m = new LinkedHashMap<>();
      m.put("ndcg_cut_10", ndcg(ranked, rels, 10));
      m.put("recip_rank", reciprocalRank(ranked, rels, Integer.MAX_VALUE));
      m.put("mrr_10", reciprocalRank(ranked, rels, 10));
      m.put("recall_100", recall(ranked, rels, 100));
      per.put(q, m);
    }
    Map<String, Double> mean = new LinkedHashMap<>();
    for (String name : MEASURES) {
      mean.put(
          name,
          per.values().stream().mapToDouble(m -> m.getOrDefault(name, 0.0)).average().orElse(0.0));
    }
    return new Evaluation(per, mean, per.size());
  }

  private static double log2(int x) {
    return Math.log(x) / Math.log(2);
  }
}

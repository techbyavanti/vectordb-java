package dev.vectordb.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MetricsTest {

  private static final double EPS = 1e-12;

  private static double log2(double x) {
    return Math.log(x) / Math.log(2);
  }

  // Judgments: d1=2, d2=1, d4=1 relevant; d3 judged not relevant. Ranked: d3, d1, d5, d2.
  private static final Map<String, Integer> RELS = Map.of("d1", 2, "d2", 1, "d3", 0, "d4", 1);
  private static final List<Run.Entry> RANKED =
      List.of(
          new Run.Entry("d3", 4),
          new Run.Entry("d1", 3),
          new Run.Entry("d5", 2),
          new Run.Entry("d2", 1));

  @Test
  void ndcgMatchesHandComputation() {
    double dcg = 2 / log2(3) + 1 / log2(5);
    double idcg = 2 / log2(2) + 1 / log2(3) + 1 / log2(4);
    assertEquals(dcg / idcg, Metrics.ndcg(RANKED, RELS, 10), EPS);
  }

  @Test
  void ndcgCutoffAppliesToRunAndIdeal() {
    double dcg = 2 / log2(3);
    double idcg = 2 / log2(2) + 1 / log2(3);
    assertEquals(dcg / idcg, Metrics.ndcg(RANKED, RELS, 2), EPS);
  }

  @Test
  void ndcgIsZeroWithoutRelevantDocuments() {
    assertEquals(0.0, Metrics.ndcg(RANKED, Map.of("d3", 0), 10), EPS);
  }

  @Test
  void negativeJudgmentsGiveNoGain() {
    List<Run.Entry> r = List.of(new Run.Entry("a", 2), new Run.Entry("b", 1));
    assertEquals(1.0 / log2(3), Metrics.ndcg(r, Map.of("a", -1, "b", 1), 10), EPS);
  }

  @Test
  void reciprocalRankAndCutoff() {
    assertEquals(0.5, Metrics.reciprocalRank(RANKED, RELS, Integer.MAX_VALUE), EPS);
    assertEquals(0.0, Metrics.reciprocalRank(RANKED, RELS, 1), EPS);
  }

  @Test
  void recallCountsAllJudgedRelevant() {
    assertEquals(2.0 / 3, Metrics.recall(RANKED, RELS, 100), EPS);
    assertEquals(1.0 / 3, Metrics.recall(RANKED, RELS, 2), EPS);
  }

  @Test
  void tiesBreakByDocIdDescendingLikeTrecEval() {
    Run run =
        new Run(
            Map.of(
                "q", List.of(new Run.Entry("a", 1), new Run.Entry("c", 1), new Run.Entry("b", 1))));
    assertEquals(List.of("c", "b", "a"), run.ranked("q").stream().map(Run.Entry::docId).toList());
  }

  @Test
  void evaluateAveragesOverQueriesInRunAndQrels() {
    Qrels qrels =
        new Qrels(Map.of("q1", Map.of("a", 1), "q2", Map.of("b", 1), "q3", Map.of("c", 1)));
    Run run =
        Run.fromRankedIds(Map.of("q1", List.of("a"), "q2", List.of("x", "b"), "q9", List.of("a")));
    Metrics.Evaluation ev = Metrics.evaluate(run, qrels);
    assertEquals(2, ev.queries());
    assertEquals((1.0 + 0.5) / 2, ev.mean().getOrDefault("recip_rank", -1.0), EPS);
  }

  @Test
  void annRecallWithTiesCreditsEqualDistances() {
    // true 3rd distance is 5.0; returned items at 1, 5 (a tie), and 9
    assertEquals(2.0 / 3, Metrics.annRecallWithTies(new double[] {1, 5, 9}, 5.0, 3, 1e-3), EPS);
    assertEquals(1.0, Metrics.annRecallWithTies(new double[] {1, 5, 5.0005}, 5.0, 3, 1e-3), EPS);
  }

  @Test
  void annRecall() {
    int[] truth = {5, 3, 9, 1};
    assertEquals(2.0 / 3, Metrics.annRecall(List.of(3, 7, 5), truth, 3), EPS);
    assertEquals(
        1.0 / 3,
        Metrics.annRecall(List.of(3, 7, 1, 5), truth, 3),
        EPS,
        "only the top k returned count");
    assertThrows(IllegalArgumentException.class, () -> Metrics.annRecall(List.of(1), truth, 5));
  }
}

package dev.vectordb.index;

import java.util.function.IntPredicate;
import org.jspecify.annotations.Nullable;

/**
 * Searches an {@link HnswGraph} (ADR-0004, decision 5): a beam of 1 from the entry node down to
 * level 1, then a beam of {@code max(ef, k)} on level 0. Nodes that {@code accept} rejects are
 * traversed but never returned (Lucene {@code acceptOrds}).
 *
 * <p>This class is thread-safe. Each thread reuses its own visited set.
 */
public final class HnswSearcher {

  /**
   * Search result, best first.
   *
   * @param nodes node of each hit
   * @param scores score of each hit, from the {@link QueryScorer}
   */
  @SuppressWarnings("ArrayRecordComponent") // internal result; copies would cost time per search
  public record Result(int[] nodes, float[] scores) {
    public int size() {
      return nodes.length;
    }
  }

  private static final ThreadLocal<VisitedSet> VISITED =
      ThreadLocal.withInitial(() -> new VisitedSet(1024));

  private HnswSearcher() {}

  /**
   * Returns up to {@code k} accepted nodes with the highest scores.
   *
   * @param accept nodes that may be returned, or null for all
   * @param ef beam width on level 0; raised to {@code k} when smaller
   */
  public static Result search(
      HnswGraph graph, QueryScorer scorer, @Nullable IntPredicate accept, int k, int ef) {
    if (k < 1) {
      throw new IllegalArgumentException("k must be at least 1");
    }
    if (graph.entryNode() < 0) {
      return new Result(new int[0], new float[0]);
    }
    VisitedSet visited = VISITED.get();
    int[] buf = new int[2 * graph.maxConnections()];
    ScoredQueue results = new ScoredQueue(Math.max(ef, k) + 1, false);
    ScoredQueue candidates = new ScoredQueue(64, true);
    int[] entry = {graph.entryNode()};
    for (int level = graph.topLevel(); level > 0; level--) {
      searchLayer(graph, level, entry, 1, 1, scorer, null, visited, results, candidates, buf);
      entry[0] = best(results);
    }
    searchLayer(
        graph, 0, entry, 1, Math.max(ef, k), scorer, accept, visited, results, candidates, buf);
    while (results.size() > k) {
      results.pop();
    }
    int n = results.size();
    int[] nodes = new int[n];
    float[] scores = new float[n];
    for (int i = n - 1; i >= 0; i--) {
      scores[i] = results.topScore();
      nodes[i] = results.pop();
    }
    return new Result(nodes, scores);
  }

  /**
   * Greedy beam search on one level. On return, {@code results} (a min-heap) holds up to {@code ef}
   * accepted nodes with the highest scores.
   */
  static void searchLayer(
      HnswGraph graph,
      int level,
      int[] entryNodes,
      int entryCount,
      int ef,
      QueryScorer scorer,
      @Nullable IntPredicate accept,
      VisitedSet visited,
      ScoredQueue results,
      ScoredQueue candidates,
      int[] buf) {
    results.clear();
    candidates.clear();
    visited.reset(graph.size());
    for (int i = 0; i < entryCount; i++) {
      int node = entryNodes[i];
      if (!visited.add(node)) {
        continue;
      }
      float s = scorer.score(node);
      candidates.push(s, node);
      if (accept == null || accept.test(node)) {
        results.push(s, node);
      }
    }
    while (results.size() > ef) {
      results.pop();
    }
    while (candidates.size() > 0) {
      float best = candidates.topScore();
      if (results.size() >= ef && best < results.topScore()) {
        break; // no candidate can improve the results
      }
      int current = candidates.pop();
      int n = graph.neighbors(level, current, buf);
      for (int i = 0; i < n; i++) {
        int node = buf[i];
        if (!visited.add(node)) {
          continue;
        }
        float s = scorer.score(node);
        if (results.size() < ef || s > results.topScore()) {
          candidates.push(s, node);
          if (accept == null || accept.test(node)) {
            results.push(s, node);
            if (results.size() > ef) {
              results.pop();
            }
          }
        }
      }
    }
  }

  private static int best(ScoredQueue minHeap) {
    int best = minHeap.nodeAt(0);
    float bestScore = minHeap.scoreAt(0);
    for (int i = 1; i < minHeap.size(); i++) {
      if (minHeap.scoreAt(i) > bestScore) {
        bestScore = minHeap.scoreAt(i);
        best = minHeap.nodeAt(i);
      }
    }
    return best;
  }
}

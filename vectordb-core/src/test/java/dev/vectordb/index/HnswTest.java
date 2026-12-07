package dev.vectordb.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HnswTest {

  private static final int N = 5000;
  private static final int DIM = 32;

  private static float[] vectors(int n, long seed, boolean normalize) {
    Random rnd = new Random(seed);
    float[] v = new float[n * DIM];
    for (int i = 0; i < n; i++) {
      double norm = 0;
      for (int j = 0; j < DIM; j++) {
        v[i * DIM + j] = (float) rnd.nextGaussian();
        norm += v[i * DIM + j] * v[i * DIM + j];
      }
      if (normalize) {
        for (int j = 0; j < DIM; j++) {
          v[i * DIM + j] /= (float) Math.sqrt(norm);
        }
      }
    }
    return v;
  }

  /** Dot product (cosine on normalized vectors) or negative squared L2 distance. */
  private static float score(float[] a, int ai, float[] b, int bi, boolean l2) {
    float s = 0;
    for (int j = 0; j < DIM; j++) {
      float x = a[ai * DIM + j];
      float y = b[bi * DIM + j];
      s += l2 ? (x - y) * (x - y) : x * y;
    }
    return l2 ? -s : s;
  }

  private static int[] exactTopK(
      float[] base, float[] queries, int q, int k, boolean l2, IntPredicate accept) {
    Integer[] order = new Integer[base.length / DIM];
    for (int i = 0; i < order.length; i++) {
      order[i] = i;
    }
    Arrays.sort(
        order,
        (x, y) -> Float.compare(score(queries, q, base, y, l2), score(queries, q, base, x, l2)));
    return Arrays.stream(order).filter(accept::test).limit(k).mapToInt(Integer::intValue).toArray();
  }

  private static double recall(boolean l2, IntPredicate accept, int ef) {
    float[] base = vectors(N, 1, !l2);
    float[] queries = vectors(50, 2, !l2);
    OnHeapHnswGraph g =
        HnswBuilder.build(
            N, (a, b) -> score(base, a, base, b, l2), 16, 100, HnswBuilder.DEFAULT_SEED);
    int k = 10;
    double found = 0;
    for (int q = 0; q < 50; q++) {
      int qi = q;
      HnswSearcher.Result r =
          HnswSearcher.search(g, node -> score(queries, qi, base, node, l2), accept, k, ef);
      Set<Integer> truth = new HashSet<>();
      for (int t : exactTopK(base, queries, q, k, l2, accept)) {
        truth.add(t);
      }
      for (int node : r.nodes()) {
        assertTrue(accept.test(node), "returned a rejected node " + node);
        if (truth.contains(node)) {
          found++;
        }
      }
      for (int i = 1; i < r.size(); i++) {
        assertTrue(r.scores()[i - 1] >= r.scores()[i], "best first");
      }
    }
    return found / (50.0 * k);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void recallMatchesExactSearch(boolean l2) {
    double r = recall(l2, node -> true, 100);
    assertTrue(r >= 0.95, "recall@10 = " + r);
  }

  /** Rejected nodes (deleted rows) are traversed but never returned. */
  @Test
  void rejectedNodesAreNeverReturned() {
    double r = recall(true, node -> node % 3 != 0, 100);
    assertTrue(r >= 0.95, "recall@10 over accepted nodes = " + r);
  }

  @Test
  void graphRespectsLimitsAndHasNoBadLinks() {
    float[] base = vectors(N, 1, true);
    OnHeapHnswGraph g = HnswBuilder.build(N, (a, b) -> score(base, a, base, b, false), 8, 50, 7);
    assertEquals(g.topLevel(), g.levelOf(g.entryNode()), "entry node is on the top level");
    int[] buf = new int[16];
    for (int level = 0; level <= g.topLevel(); level++) {
      int max = level == 0 ? 16 : 8;
      for (int node : g.nodesOnLevel(level)) {
        int n = g.neighbors(level, node, buf);
        assertTrue(n <= max, "degree within the limit");
        assertTrue(n > 0 || g.nodesOnLevel(level).length == 1, "node " + node + " is linked");
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < n; i++) {
          assertNotEquals(node, buf[i], "no self link");
          assertTrue(g.levelOf(buf[i]) >= level, "neighbor is on the level");
          assertTrue(seen.add(buf[i]), "no duplicate link");
        }
      }
    }
  }

  @Test
  void sameSeedBuildsTheSameGraph() {
    float[] base = vectors(1000, 3, false);
    NodeScorer s = (a, b) -> score(base, a, base, b, true);
    OnHeapHnswGraph a = HnswBuilder.build(1000, s, 16, 100, 42);
    OnHeapHnswGraph b = HnswBuilder.build(1000, s, 16, 100, 42);
    assertEquals(a.entryNode(), b.entryNode());
    int[] x = new int[32];
    int[] y = new int[32];
    for (int node = 0; node < 1000; node++) {
      int n = a.neighbors(0, node, x);
      assertEquals(n, b.neighbors(0, node, y));
      assertArrayEquals(Arrays.copyOf(x, n), Arrays.copyOf(y, n));
    }
  }

  @Test
  void emptyAndSingleNodeGraphs() {
    OnHeapHnswGraph empty = HnswBuilder.build(0, (a, b) -> 0f, 16, 100, 42);
    assertEquals(0, HnswSearcher.search(empty, n -> 0f, null, 5, 10).size());
    OnHeapHnswGraph one = HnswBuilder.build(1, (a, b) -> 0f, 16, 100, 42);
    assertArrayEquals(new int[] {0}, HnswSearcher.search(one, n -> 1f, null, 5, 10).nodes());
  }

  @Test
  void queueOrdersNegativeAndPositiveScores() {
    ScoredQueue min = new ScoredQueue(2, false);
    ScoredQueue max = new ScoredQueue(2, true);
    float[] scores = {3f, -1f, 0f, -7.5f, 2f, 100f, -0f};
    for (int i = 0; i < scores.length; i++) {
      min.push(scores[i], i);
      max.push(scores[i], i);
    }
    float last = Float.NEGATIVE_INFINITY;
    while (min.size() > 0) {
      float s = min.topScore();
      assertTrue(s >= last);
      last = s;
      min.pop();
    }
    last = Float.POSITIVE_INFINITY;
    while (max.size() > 0) {
      float s = max.topScore();
      assertTrue(s <= last);
      last = s;
      max.pop();
    }
  }
}

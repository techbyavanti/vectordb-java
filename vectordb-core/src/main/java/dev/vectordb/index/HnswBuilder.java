package dev.vectordb.index;

import java.util.SplittableRandom;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Builds an HNSW graph (ADR-0004, decision 4), after hnswlib and Lucene {@code HnswGraphBuilder}.
 *
 * <ul>
 *   <li>Nodes are inserted in order {@code 0..size-1}. The level of a node is {@code floor(-ln(U) /
 *       ln(M))}, with a {@link SplittableRandom} of a fixed seed, so a build is repeatable.
 *   <li>An insertion descends with a beam of 1 to its level, then searches each lower level with a
 *       beam of {@code efConstruction} and keeps up to {@code M} neighbors ({@code 2 * M} on level
 *       0) with the diversity rule: a candidate is dropped when it is more similar to an already
 *       selected neighbor than to the new node.
 *   <li>Back links: the new node is added to each selected neighbor. When that list is full, the
 *       worst non-diverse neighbor is removed, else the worst (Lucene).
 * </ul>
 *
 * <p>This class is not thread-safe.
 */
public final class HnswBuilder {

  /** Default maximum neighbors per node on upper levels (hnswlib and Lucene). */
  public static final int DEFAULT_M = 16;

  /** Default build beam (Lucene's {@code DEFAULT_BEAM_WIDTH}). */
  public static final int DEFAULT_EF_CONSTRUCTION = 100;

  /** Default seed of the level generator (Lucene's). */
  public static final long DEFAULT_SEED = 42;

  private final NodeScorer scorer;
  private final int efConstruction;
  private final OnHeapHnswGraph graph;
  private final VisitedSet visited;
  private final ScoredQueue results;
  private final ScoredQueue candidates;
  private final int[] buf;
  private final int[] selNodes;
  private final float[] selScores;

  private HnswBuilder(int size, NodeScorer scorer, int m, int efConstruction, long seed) {
    this.scorer = scorer;
    this.efConstruction = efConstruction;
    double ml = 1 / Math.log(m);
    SplittableRandom random = new SplittableRandom(seed);
    int[] levels = new int[size];
    for (int i = 0; i < size; i++) {
      double u;
      do {
        u = random.nextDouble();
      } while (u == 0.0); // log(0) is undefined
      levels[i] = (int) (-Math.log(u) * ml);
    }
    this.graph = new OnHeapHnswGraph(size, m, levels);
    this.visited = new VisitedSet(size);
    this.results = new ScoredQueue(efConstruction + 1, false);
    this.candidates = new ScoredQueue(64, true);
    this.buf = new int[2 * m + 1];
    this.selNodes = new int[Math.max(efConstruction, 2 * m) + 1];
    this.selScores = new float[selNodes.length];
  }

  /** Insertions between two checks of the cancellation flag. */
  static final int CANCEL_CHECK_NODES = 1024;

  /**
   * Builds a graph over {@code size} nodes.
   *
   * @param m maximum neighbors on upper levels, at least 2
   * @param efConstruction build beam, at least 1
   */
  public static OnHeapHnswGraph build(
      int size, NodeScorer scorer, int m, int efConstruction, long seed) {
    return build(size, scorer, m, efConstruction, seed, () -> false);
  }

  /**
   * As {@link #build(int, NodeScorer, int, int, long)}, but stops when {@code cancelled} returns
   * true. It is checked every {@link #CANCEL_CHECK_NODES} insertions.
   *
   * @throws CancellationException when the build was cancelled
   */
  public static OnHeapHnswGraph build(
      int size,
      NodeScorer scorer,
      int m,
      int efConstruction,
      long seed,
      BooleanSupplier cancelled) {
    if (size < 0 || m < 2 || efConstruction < 1) {
      throw new IllegalArgumentException("size >= 0, m >= 2, and efConstruction >= 1 required");
    }
    HnswBuilder b = new HnswBuilder(size, scorer, m, efConstruction, seed);
    for (int node = 0; node < size; node++) {
      if (node % CANCEL_CHECK_NODES == 0 && cancelled.getAsBoolean()) {
        throw new CancellationException("graph build cancelled at node " + node);
      }
      b.insert(node);
    }
    return b.graph;
  }

  private void insert(int node) {
    int level = graph.levelOf(node);
    if (graph.entryNode() < 0) {
      graph.setEntry(node, level);
      return;
    }
    QueryScorer toNode = other -> scorer.score(node, other);
    int[] entries = {graph.entryNode()};
    int entryCount = 1;
    for (int l = graph.topLevel(); l > level; l--) {
      HnswSearcher.searchLayer(
          graph, l, entries, 1, 1, toNode, null, visited, results, candidates, buf, Long.MAX_VALUE);
      entries[0] = results.topNode(); // ef = 1: the only result
    }
    for (int l = Math.min(level, graph.topLevel()); l >= 0; l--) {
      HnswSearcher.searchLayer(
          graph,
          l,
          entries,
          entryCount,
          efConstruction,
          toNode,
          null,
          visited,
          results,
          candidates,
          buf,
          Long.MAX_VALUE);
      // Candidates best first.
      int n = results.size();
      int[] cand = new int[n];
      float[] candScores = new float[n];
      for (int i = n - 1; i >= 0; i--) {
        candScores[i] = results.topScore();
        cand[i] = results.pop();
      }
      int selected = selectDiverse(cand, candScores, n, graph.maxConnections(l));
      graph.setNeighbors(l, node, selNodes, selScores, selected);
      for (int i = 0; i < selected; i++) {
        addBackLink(l, selNodes[i], node, selScores[i]);
      }
      entries = cand; // all candidates seed the next level, as in Lucene
      entryCount = n;
    }
    if (level > graph.topLevel()) {
      graph.setEntry(node, level);
    }
  }

  /**
   * Diversity rule: walks the candidates best first and keeps one when it is less similar to every
   * kept neighbor than to the base node. Writes the kept ones to {@link #selNodes}.
   */
  private int selectDiverse(int[] cand, float[] candScores, int n, int max) {
    int kept = 0;
    for (int i = 0; i < n && kept < max; i++) {
      int c = cand[i];
      float toBase = candScores[i];
      if (isDiverse(c, toBase, selNodes, kept)) {
        selNodes[kept] = c;
        selScores[kept] = toBase;
        kept++;
      }
    }
    return kept;
  }

  private boolean isDiverse(int candidate, float toBase, int[] kept, int keptCount) {
    for (int j = 0; j < keptCount; j++) {
      if (scorer.score(candidate, kept[j]) > toBase) {
        return false;
      }
    }
    return true;
  }

  /** Adds {@code node} to the neighbors of {@code target} on {@code level}, keeping them sorted. */
  private void addBackLink(int level, int target, int node, float score) {
    int count = graph.count(level, target);
    int[] nodes = new int[count + 1];
    float[] scores = new float[count + 1];
    int out = 0;
    boolean placed = false;
    for (int i = 0; i < count; i++) {
      float s = graph.linkScore(level, target, i);
      if (!placed && score > s) {
        nodes[out] = node;
        scores[out++] = score;
        placed = true;
      }
      nodes[out] = graph.neighbor(level, target, i);
      scores[out++] = s;
    }
    if (!placed) {
      nodes[out] = node;
      scores[out++] = score;
    }
    int max = graph.maxConnections(level);
    if (out > max) {
      int remove = worstNonDiverse(nodes, scores, out);
      System.arraycopy(nodes, remove + 1, nodes, remove, out - remove - 1);
      System.arraycopy(scores, remove + 1, scores, remove, out - remove - 1);
      out--;
    }
    graph.setNeighbors(level, target, nodes, scores, out);
  }

  /**
   * Index of the worst neighbor that is more similar to a better neighbor than to the base node, or
   * the last (worst) index when every neighbor is diverse. {@code scores} is sorted best first.
   */
  private int worstNonDiverse(int[] nodes, float[] scores, int n) {
    for (int i = n - 1; i > 0; i--) {
      for (int j = 0; j < i; j++) {
        if (scorer.score(nodes[i], nodes[j]) > scores[i]) {
          return i;
        }
      }
    }
    return n - 1;
  }
}

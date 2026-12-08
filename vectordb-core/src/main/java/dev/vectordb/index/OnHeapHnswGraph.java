package dev.vectordb.index;

import java.util.Arrays;

/**
 * The graph that {@link HnswBuilder} fills. Each link also keeps its score, so that a full neighbor
 * list can be pruned without new scores for the links it holds. Level 0 uses flat arrays; the few
 * nodes above level 0 have one array each.
 *
 * <p>Not thread-safe while {@link HnswBuilder} builds it; read-only, and safe to search from many
 * threads, after the build.
 */
public final class OnHeapHnswGraph implements HnswGraph {

  private final int size;
  private final int m;
  private final int maxConn0;
  private final int[] levelOf;

  private final int[] count0;
  private final int[] nbrs0;
  private final float[] scores0;

  /** Per node with level L > 0: counts of levels 1..L, then neighbors and scores, M per level. */
  private final int[][] upperCounts;

  private final int[][] upperNbrs;
  private final float[][] upperScores;

  private int topLevel = -1;
  private int entryNode = -1;

  OnHeapHnswGraph(int size, int m, int[] levelOf) {
    this.size = size;
    this.m = m;
    this.maxConn0 = 2 * m;
    this.levelOf = levelOf;
    this.count0 = new int[size];
    this.nbrs0 = new int[size * maxConn0];
    this.scores0 = new float[size * maxConn0];
    this.upperCounts = new int[size][];
    this.upperNbrs = new int[size][];
    this.upperScores = new float[size][];
    for (int node = 0; node < size; node++) {
      int level = levelOf[node];
      if (level > 0) {
        upperCounts[node] = new int[level];
        upperNbrs[node] = new int[level * m];
        upperScores[node] = new float[level * m];
      }
    }
  }

  @Override
  public int size() {
    return size;
  }

  @Override
  public int topLevel() {
    return topLevel;
  }

  @Override
  public int entryNode() {
    return entryNode;
  }

  @Override
  public int maxConnections() {
    return m;
  }

  /** Level of {@code node}: it is on levels 0 to this value. */
  public int levelOf(int node) {
    return levelOf[node];
  }

  /** The nodes on {@code level}, in ascending order. */
  public int[] nodesOnLevel(int level) {
    if (level == 0) {
      int[] all = new int[size];
      Arrays.setAll(all, i -> i);
      return all;
    }
    int n = 0;
    for (int node = 0; node < size; node++) {
      if (levelOf[node] >= level) {
        n++;
      }
    }
    int[] out = new int[n];
    int i = 0;
    for (int node = 0; node < size; node++) {
      if (levelOf[node] >= level) {
        out[i++] = node;
      }
    }
    return out;
  }

  @Override
  public int neighbors(int level, int node, int[] out) {
    int n = count(level, node);
    if (level == 0) {
      System.arraycopy(nbrs0, node * maxConn0, out, 0, n);
    } else {
      System.arraycopy(upperNbrs[node], (level - 1) * m, out, 0, n);
    }
    return n;
  }

  void setEntry(int node, int level) {
    entryNode = node;
    topLevel = level;
  }

  int maxConnections(int level) {
    return level == 0 ? maxConn0 : m;
  }

  int count(int level, int node) {
    if (level == 0) {
      return count0[node];
    }
    checkOnLevel(level, node);
    return upperCounts[node][level - 1];
  }

  int neighbor(int level, int node, int i) {
    return level == 0 ? nbrs0[node * maxConn0 + i] : upperNbrs[node][(level - 1) * m + i];
  }

  float linkScore(int level, int node, int i) {
    return level == 0 ? scores0[node * maxConn0 + i] : upperScores[node][(level - 1) * m + i];
  }

  /** Replaces the neighbors of {@code node} on {@code level}; they must be sorted best first. */
  void setNeighbors(int level, int node, int[] nodes, float[] scores, int n) {
    if (level == 0) {
      System.arraycopy(nodes, 0, nbrs0, node * maxConn0, n);
      System.arraycopy(scores, 0, scores0, node * maxConn0, n);
      count0[node] = n;
    } else {
      checkOnLevel(level, node);
      System.arraycopy(nodes, 0, upperNbrs[node], (level - 1) * m, n);
      System.arraycopy(scores, 0, upperScores[node], (level - 1) * m, n);
      upperCounts[node][level - 1] = n;
    }
  }

  private void checkOnLevel(int level, int node) {
    if (levelOf[node] < level) {
      throw new IllegalArgumentException("node " + node + " is not on level " + level);
    }
  }
}

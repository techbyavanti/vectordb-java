package dev.vectordb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion (ADR-0006): the fused score of a record is the sum over the ranked lists
 * that contain it of {@code weight / (k + rank)}, with ranks from 1 and a weight for each list
 * (default 1, as in Elasticsearch and Qdrant). Only ranks count, so the lists may have scores on
 * different scales.
 *
 * <p>Ties are broken by the best rank in any list, then by record ID, so the result does not depend
 * on hash order.
 */
public final class Rrf {

  /** The constant {@code k} of Cormack et al. (2009), also the Elasticsearch default. */
  public static final int DEFAULT_K = 60;

  private Rrf() {}

  private static final class Fused {
    final Hit first;
    double score;
    int bestRank = Integer.MAX_VALUE;

    Fused(Hit first) {
      this.first = first;
    }
  }

  /**
   * Fuses ranked lists (each best first) and returns the top {@code limit}. A hit's score is its
   * fused score; its metadata comes from the first list that contains it.
   */
  public static List<Hit> fuse(List<List<Hit>> lists, int k, int limit) {
    double[] weights = new double[lists.size()];
    Arrays.fill(weights, 1.0);
    return fuse(lists, weights, k, limit);
  }

  /**
   * Weighted fusion: list {@code i} adds {@code weights[i] / (k + rank)}. A weight of 0 leaves the
   * list out.
   */
  public static List<Hit> fuse(List<List<Hit>> lists, double[] weights, int k, int limit) {
    if (k < 1 || limit < 1) {
      throw new IllegalArgumentException("k and limit must be at least 1");
    }
    if (weights.length != lists.size()) {
      throw new IllegalArgumentException("one weight for each list required");
    }
    for (double w : weights) {
      if (!(w >= 0 && Double.isFinite(w))) {
        throw new IllegalArgumentException("weights must be finite and not negative: " + w);
      }
    }
    Map<String, Fused> byId = new HashMap<>();
    for (int l = 0; l < lists.size(); l++) {
      List<Hit> list = lists.get(l);
      double weight = weights[l];
      if (weight == 0) {
        continue;
      }
      for (int i = 0; i < list.size(); i++) {
        Hit h = list.get(i);
        int rank = i + 1;
        Fused f = byId.computeIfAbsent(h.id(), id -> new Fused(h));
        f.score += weight / (k + rank);
        f.bestRank = Math.min(f.bestRank, rank);
      }
    }
    List<Fused> all = new ArrayList<>(byId.values());
    all.sort(
        Comparator.comparingDouble((Fused f) -> -f.score)
            .thenComparingInt(f -> f.bestRank)
            .thenComparing(f -> f.first.id()));
    List<Hit> out = new ArrayList<>(Math.min(limit, all.size()));
    for (int i = 0; i < Math.min(limit, all.size()); i++) {
      Fused f = all.get(i);
      out.add(new Hit(f.first.id(), (float) f.score, f.first.metadata()));
    }
    return out;
  }
}

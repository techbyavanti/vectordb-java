package dev.vectordb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion (ADR-0006): the fused score of a record is the sum over the ranked lists
 * that contain it of {@code 1 / (k + rank)}, with ranks from 1. Only ranks count, so the lists may
 * have scores on different scales.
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
    if (k < 1 || limit < 1) {
      throw new IllegalArgumentException("k and limit must be at least 1");
    }
    Map<String, Fused> byId = new HashMap<>();
    for (List<Hit> list : lists) {
      for (int i = 0; i < list.size(); i++) {
        Hit h = list.get(i);
        int rank = i + 1;
        Fused f = byId.computeIfAbsent(h.id(), id -> new Fused(h));
        f.score += 1.0 / (k + rank);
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

package dev.vectordb.storage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Selects the segments for one compaction (ADR-0001 decision 10), after Lucene's {@code
 * TieredMergePolicy}.
 *
 * <ul>
 *   <li>Size tiers: the live rows of a segment (rows minus deleted rows) put it in a tier. Tier 0
 *       holds segments below {@code floorRows * segmentsPerTier} live rows; each next tier is
 *       {@code segmentsPerTier} times larger. Segments smaller than {@code floorRows} count as
 *       {@code floorRows}, as Lucene's floor segment size does.
 *   <li>When a tier holds {@code segmentsPerTier} segments or more, its {@code segmentsPerTier}
 *       smallest segments merge into one. The lowest such tier goes first.
 *   <li>Otherwise, a segment with more than {@link #DELETED_RATIO} of its rows deleted is rewritten
 *       alone, without the deleted rows. The segment with the highest ratio goes first.
 * </ul>
 *
 * <p>A compaction rewrites only the selected segments. This class is stateless and thread-safe.
 */
public final class CompactionPolicy {

  /** A segment with more deleted rows than this fraction is rewritten (Lucene default: 20%). */
  public static final double DELETED_RATIO = 0.20;

  private CompactionPolicy() {}

  /**
   * Returns the IDs of the segments to merge, in ascending order, or an empty list when no
   * compaction is due.
   *
   * @param floorRows the live rows below which a segment counts as floor size (the memtable limit)
   * @param segmentsPerTier segments per tier, and segments per merge (Lucene default: 8)
   */
  public static List<Long> select(
      List<Manifest.SegmentEntry> segments, int floorRows, int segmentsPerTier) {
    if (floorRows < 1 || segmentsPerTier < 2) {
      throw new IllegalArgumentException("floorRows >= 1 and segmentsPerTier >= 2 required");
    }
    Map<Integer, List<Manifest.SegmentEntry>> tiers = new TreeMap<>();
    for (Manifest.SegmentEntry s : segments) {
      tiers
          .computeIfAbsent(tier(live(s), floorRows, segmentsPerTier), t -> new ArrayList<>())
          .add(s);
    }
    for (List<Manifest.SegmentEntry> tier : tiers.values()) {
      if (tier.size() >= segmentsPerTier) {
        return ids(
            tier.stream()
                .sorted(
                    Comparator.comparingLong(CompactionPolicy::live)
                        .thenComparingLong(Manifest.SegmentEntry::id))
                .limit(segmentsPerTier)
                .toList());
      }
    }
    return segments.stream()
        .filter(s -> s.rows() > 0 && (double) s.deletedRows() / s.rows() > DELETED_RATIO)
        .max(
            Comparator.comparingDouble(
                    (Manifest.SegmentEntry s) -> (double) s.deletedRows() / s.rows())
                .thenComparingLong(s -> -s.id()))
        .map(s -> List.of(s.id()))
        .orElse(List.of());
  }

  private static long live(Manifest.SegmentEntry s) {
    return (long) s.rows() - s.deletedRows();
  }

  private static int tier(long liveRows, int floorRows, int segmentsPerTier) {
    long size = Math.max(liveRows, floorRows);
    long bound = (long) floorRows * segmentsPerTier;
    int t = 0;
    while (size >= bound && bound < Long.MAX_VALUE / segmentsPerTier) {
      bound *= segmentsPerTier;
      t++;
    }
    return t;
  }

  private static List<Long> ids(List<Manifest.SegmentEntry> selected) {
    return selected.stream().map(Manifest.SegmentEntry::id).sorted().toList();
  }
}

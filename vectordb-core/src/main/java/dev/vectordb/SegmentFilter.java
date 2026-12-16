package dev.vectordb;

import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.BitSet;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * The filter of one query on one segment (ADR-0004 decisions 6 and 7). When the metadata index of
 * the segment answers the filter, matching rows come from its bit set, and the selectivity is the
 * count of those rows. Else each row's metadata is decoded and tested, and the selectivity comes
 * from a sample of rows. Not thread-safe: one instance for each query and segment.
 */
final class SegmentFilter {

  /**
   * Selectivity below which an exact scan beats the graph when the filter comes from the row
   * metadata: the scan reads every row (measured, `filtered-search.md`).
   */
  static final double SAMPLED_EXACT_BELOW = 0.03;

  /**
   * Selectivity below which an exact scan beats the graph when the index answers the filter: the
   * scan scores only the index rows (measured, `metadata-index.md`).
   */
  static final double INDEXED_EXACT_BELOW = 0.15;

  private final SegmentView view;
  private final Predicate<Map<String, Object>> predicate;
  private final @Nullable RowMatch indexed;
  private double selectivity = Double.NaN; // computed on first use

  private SegmentFilter(
      SegmentView view, Predicate<Map<String, Object>> predicate, @Nullable RowMatch indexed) {
    this.view = view;
    this.predicate = predicate;
    this.indexed = indexed;
  }

  /** The filter on {@code view}: from the index when it answers, else from the metadata. */
  static SegmentFilter of(SegmentView view, Predicate<Map<String, Object>> predicate)
      throws IOException {
    RowMatch m = predicate instanceof IndexableFilter f ? f.rows(view.ref().index()) : null;
    return new SegmentFilter(view, predicate, m);
  }

  /**
   * Estimated fraction of the rows that match: the count of index rows, or a sample of rows when
   * the index did not answer.
   *
   * @throws UncheckedIOException if the metadata of a sampled row cannot be read
   */
  double selectivity() {
    if (Double.isNaN(selectivity)) {
      RowMatch m = indexed;
      int rows = view.segment().rows();
      try {
        selectivity =
            m != null
                ? rows == 0 ? 0 : (double) m.rows().cardinality() / rows
                : sampleSelectivity(view, predicate);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return selectivity;
  }

  /** Selectivity below which an exact scan of this segment is faster than the graph. */
  double exactScanBelow() {
    return indexed == null ? SAMPLED_EXACT_BELOW : INDEXED_EXACT_BELOW;
  }

  /**
   * The rows that can match, from the index, or null when the index did not answer. Every matching
   * row is in it; {@link #matches} still decides.
   */
  @Nullable BitSet candidates() {
    return indexed == null ? null : indexed.rows();
  }

  /**
   * True when {@code row} passes the filter. Deleted rows are not checked here.
   *
   * @throws UncheckedIOException if the metadata of the row cannot be read
   */
  boolean matches(int row) {
    RowMatch m = indexed;
    if (m != null) {
      if (!m.rows().get(row)) {
        return false;
      }
      if (m.exact()) {
        return true;
      }
    }
    return test(view.segment(), predicate, row);
  }

  private static boolean test(Segment seg, Predicate<Map<String, Object>> predicate, int row) {
    try {
      return predicate.test(MetadataCodec.decode(seg.metadataBytes(row)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Fraction of a sample of live rows that pass {@code predicate}. The sample is random with a seed
   * per segment, so it is repeatable; a fixed stride would alias with periodic data (lesson L22).
   */
  private static double sampleSelectivity(SegmentView v, Predicate<Map<String, Object>> predicate)
      throws IOException {
    Segment seg = v.segment();
    int live = 0;
    int pass = 0;
    for (int row :
        SegmentSearch.sampleRows(seg.rows(), SegmentSearch.FILTER_SAMPLE_ROWS, seg.id())) {
      if (v.isLive(row)) {
        live++;
        if (predicate.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
          pass++;
        }
      }
    }
    return live == 0 ? 0 : (double) pass / live;
  }
}

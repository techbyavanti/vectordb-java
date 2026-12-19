package dev.vectordb;

import dev.vectordb.storage.DeletedRows;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * One compaction: merges input segments into one new segment without their deleted rows (ADR-0001
 * decision 10). The writer plans it and commits it under the writer lock; {@link #run} does the
 * slow part (copy the rows, build the graph, write the file) and needs no lock, so writes go on.
 *
 * <p>Rows deleted in an input while the merge runs are carried into the new segment at the commit
 * ({@link #carriedDeletes}), through a map from input rows to new rows, as Lucene's {@code
 * IndexWriter.commitMergedDeletesAndUpdates} does.
 *
 * <p>The merge holds a reference to each input, so their files stay mapped until {@link #release}.
 * Not thread-safe: one thread runs it, and the writer commits it after {@link #run} returned.
 */
final class Merge {

  /** Rows copied between two checks of the cancellation flag. */
  private static final int CANCEL_CHECK_ROWS = 4096;

  /** The output of {@link #run}. */
  @SuppressWarnings("ArrayRecordComponent") // internal; the maps are read once, at the commit
  record Output(
      Manifest.@Nullable SegmentEntry entry, List<Manifest.RecordMove> moves, int[][] rowMaps) {}

  private final long segmentId;
  private final List<SegmentView> inputs;
  private final int rows;

  /**
   * Plans a merge. Call under the writer lock: it acquires a reference to each input.
   *
   * @param inputs the views of the input segments when the merge starts
   */
  Merge(long segmentId, List<SegmentView> inputs) {
    this.segmentId = segmentId;
    this.inputs = List.copyOf(inputs);
    int live = 0;
    for (SegmentView v : this.inputs) {
      live += v.segment().rows() - v.deleted().count();
    }
    this.rows = live;
    for (SegmentView v : this.inputs) {
      v.ref().acquire();
    }
  }

  long segmentId() {
    return segmentId;
  }

  List<Long> inputIds() {
    return inputs.stream().map(SegmentView::id).toList();
  }

  /**
   * Copies the live rows, builds the index, and writes and forces the new segment file. Needs no
   * lock. On failure or cancellation, the new file is deleted.
   *
   * @throws CancellationException when {@code cancelled} returned true
   */
  Output run(Path dir, int dim, CollectionOptions options, Metric metric, BooleanSupplier cancelled)
      throws IOException {
    try {
      NewSegment segment = new NewSegment(segmentId, dim, rows);
      List<Manifest.RecordMove> moves = new ArrayList<>(rows);
      int[][] maps = new int[inputs.size()][];
      for (int i = 0; i < inputs.size(); i++) {
        SegmentView v = inputs.get(i);
        Segment seg = v.segment();
        int[] map = new int[seg.rows()];
        Arrays.fill(map, -1);
        for (int r = 0; r < seg.rows(); r++) {
          if (r % CANCEL_CHECK_ROWS == 0 && cancelled.getAsBoolean()) {
            throw new CancellationException("merge into segment " + segmentId + " cancelled");
          }
          if (!v.deleted().isDeleted(r)) {
            String id = seg.recordId(r);
            map[r] = segment.rows();
            moves.add(new Manifest.RecordMove(id, v.id(), r, segmentId, map[r]));
            segment.add(id, seg.sequence(r), seg.vector(r), seg.metadataBytes(r));
          }
        }
        maps[i] = map;
      }
      Manifest.SegmentEntry entry =
          rows > 0 ? segment.write(dir, options, metric, cancelled) : null;
      return new Output(entry, finalRows(segment, moves), finalRows(segment, maps));
    } catch (IOException | RuntimeException e) {
      try {
        Files.deleteIfExists(dir.resolve(Segment.fileName(segmentId)));
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw e;
    }
  }

  /** The moves with the rows of the written file: an IVF build puts the rows in list order. */
  private static List<Manifest.RecordMove> finalRows(
      NewSegment segment, List<Manifest.RecordMove> moves) {
    List<Manifest.RecordMove> out = new ArrayList<>(moves.size());
    for (Manifest.RecordMove m : moves) {
      out.add(
          new Manifest.RecordMove(
              m.id(), m.fromSegment(), m.fromRow(), m.toSegment(), segment.newRow(m.toRow())));
    }
    return out;
  }

  /** The row maps with the rows of the written file. */
  private static int[][] finalRows(NewSegment segment, int[][] maps) {
    for (int[] map : maps) {
      for (int r = 0; r < map.length; r++) {
        if (map[r] >= 0) {
          map[r] = segment.newRow(map[r]);
        }
      }
    }
    return maps;
  }

  /**
   * Rows of the new segment whose input row was deleted after the merge started: committed deletes
   * in {@code now}, the input views at the commit, that were not in the views at the start.
   */
  int[] carriedDeletes(Output output, List<SegmentView> now) {
    BitSet carried = new BitSet();
    for (int i = 0; i < inputs.size(); i++) {
      DeletedRows before = inputs.get(i).deleted();
      DeletedRows after = now.get(i).deleted();
      int[] map = output.rowMaps()[i];
      for (int r = 0; r < map.length; r++) {
        if (map[r] >= 0 && after.isDeleted(r) && !before.isDeleted(r)) {
          carried.set(map[r]);
        }
      }
    }
    return carried.stream().toArray();
  }

  /** Drops the references to the inputs that the plan acquired. */
  void release() throws IOException {
    IOException first = null;
    for (SegmentView v : inputs) {
      try {
        v.ref().release();
      } catch (IOException e) {
        if (first == null) {
          first = e;
        } else {
          first.addSuppressed(e);
        }
      }
    }
    if (first != null) {
      throw first;
    }
  }
}

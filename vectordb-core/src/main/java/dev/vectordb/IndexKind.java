package dev.vectordb;

import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/**
 * The approximate index that the merge thread builds for large segments (ADR-0004). A search uses
 * the index that a segment has, so a collection that changes its kind is searched correctly while
 * the merge thread rewrites its segments. Immutable and thread-safe.
 */
public enum IndexKind {
  /** A graph per segment ({@link HnswOptions}); the default. */
  HNSW {
    @Override
    int minRows(CollectionOptions options) {
      return options.hnsw().minRows();
    }

    @Override
    boolean builtIn(Segment segment) {
      return segment.graph() != null;
    }

    @Override
    Manifest.SegmentEntry build(
        NewSegment segment,
        Path dir,
        CollectionOptions options,
        Metric metric,
        BooleanSupplier cancelled)
        throws IOException {
      return segment.writeWithGraph(dir, options, metric, cancelled);
    }
  },

  /** Inverted lists per segment, with the rows in list order ({@link IvfOptions}). */
  IVF {
    @Override
    int minRows(CollectionOptions options) {
      return options.ivf().minRows();
    }

    @Override
    boolean builtIn(Segment segment) {
      return segment.ivf() != null;
    }

    @Override
    Manifest.SegmentEntry build(
        NewSegment segment,
        Path dir,
        CollectionOptions options,
        Metric metric,
        BooleanSupplier cancelled)
        throws IOException {
      return segment.writeWithLists(dir, options, metric, cancelled);
    }
  };

  /** The smallest segment that gets this index. */
  abstract int minRows(CollectionOptions options);

  /** True when {@code segment} has this index. */
  abstract boolean builtIn(Segment segment);

  /** Builds this index for {@code segment} and writes the segment file. */
  abstract Manifest.SegmentEntry build(
      NewSegment segment,
      Path dir,
      CollectionOptions options,
      Metric metric,
      BooleanSupplier cancelled)
      throws IOException;
}

package dev.vectordb;

import dev.vectordb.index.HnswBuilder;
import dev.vectordb.index.NodeScorer;
import dev.vectordb.index.OnHeapHnswGraph;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * The rows of a segment that a flush or a compaction writes, in row order, and the record locations
 * that the commit stores for them. {@link #write} builds the HNSW graph when the segment is large
 * enough (ADR-0004) and writes the file. Not thread-safe: the writer owns it.
 */
final class NewSegment {

  private final long id;
  private final int dim;
  private final float[] vectors;
  private final String[] ids;
  private final long[] sequences;
  private final byte[][] metadata;
  private final List<Manifest.RecordLocation> locations;
  private int rows;

  /**
   * @param id the segment ID
   * @param capacity the number of rows that will be added
   */
  NewSegment(long id, int dim, int capacity) {
    this.id = id;
    this.dim = dim;
    this.vectors = new float[capacity * dim];
    this.ids = new String[capacity];
    this.sequences = new long[capacity];
    this.metadata = new byte[capacity][];
    this.locations = new ArrayList<>(capacity);
  }

  /** Adds the next row. {@code vector} must be prepared for the metric. */
  void add(String recordId, long sequence, float[] vector, byte[] metadataBytes) {
    System.arraycopy(vector, 0, vectors, rows * dim, dim);
    ids[rows] = recordId;
    sequences[rows] = sequence;
    metadata[rows] = metadataBytes;
    locations.add(new Manifest.RecordLocation(recordId, sequence, id, rows));
    rows++;
  }

  int rows() {
    return rows;
  }

  /** Where each added record is stored, for the manifest commit. */
  List<Manifest.RecordLocation> locations() {
    return locations;
  }

  /**
   * Writes and forces the segment file in {@code dir}. Call it only when rows were added.
   *
   * @return the manifest entry of the new segment
   */
  Manifest.SegmentEntry write(Path dir, CollectionOptions options, Metric metric)
      throws IOException {
    return write(dir, options, metric, () -> false);
  }

  /**
   * Writes the segment without a graph, as a flush does: a flush must stay short, because writes
   * wait for it. The merge thread adds the graph later (ADR-0004 decision 2).
   */
  Manifest.SegmentEntry writeWithoutGraph(Path dir, CollectionOptions options) throws IOException {
    return write(dir, options.withHnsw(HnswOptions.OFF), Metric.DOT, () -> false);
  }

  /**
   * As {@link #write(Path, CollectionOptions, Metric)}, but the graph build stops when {@code
   * cancelled} returns true.
   *
   * @throws java.util.concurrent.CancellationException when the build was cancelled
   */
  Manifest.SegmentEntry write(
      Path dir, CollectionOptions options, Metric metric, BooleanSupplier cancelled)
      throws IOException {
    if (rows == 0 || rows != ids.length) {
      throw new IllegalStateException("added " + rows + " of " + ids.length + " rows");
    }
    SegmentWriter.write(
        dir.resolve(Segment.fileName(id)),
        id,
        dim,
        rows,
        vectors,
        ids,
        sequences,
        metadata,
        options.storage() == VectorStorage.INT8,
        graph(options.hnsw(), metric, cancelled));
    return new Manifest.SegmentEntry(id, rows, 0, 0);
  }

  /**
   * The HNSW graph of this segment, or null when it is below {@link HnswOptions#minRows}. Scores
   * use the float32 vectors (already unit length for cosine) with the collection metric.
   */
  private @Nullable OnHeapHnswGraph graph(HnswOptions h, Metric metric, BooleanSupplier cancelled) {
    if (rows < h.minRows()) {
      return null;
    }
    NodeScorer scorer = metric.isDistance() ? this::negativeSquaredDistance : this::dot;
    return HnswBuilder.build(
        rows, scorer, h.m(), h.efConstruction(), HnswBuilder.DEFAULT_SEED, cancelled);
  }

  private float dot(int a, int b) {
    float s = 0f;
    for (int j = 0, ai = a * dim, bi = b * dim; j < dim; j++) {
      s += vectors[ai + j] * vectors[bi + j];
    }
    return s;
  }

  private float negativeSquaredDistance(int a, int b) {
    float s = 0f;
    for (int j = 0, ai = a * dim, bi = b * dim; j < dim; j++) {
      float d = vectors[ai + j] - vectors[bi + j];
      s += d * d;
    }
    return -s;
  }
}

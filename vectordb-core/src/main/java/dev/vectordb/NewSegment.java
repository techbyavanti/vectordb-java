package dev.vectordb;

import dev.vectordb.index.HnswBuilder;
import dev.vectordb.index.NodeScorer;
import dev.vectordb.index.OnHeapHnswGraph;
import dev.vectordb.storage.IvfLists;
import dev.vectordb.storage.Manifest;
import dev.vectordb.storage.PqCodes;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentRows;
import dev.vectordb.storage.SegmentSections;
import dev.vectordb.storage.SegmentWriter;
import dev.vectordb.vectorization.VectorKernels;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * The rows of a segment that a flush or a compaction writes, and the record locations that the
 * commit stores for them. {@link #write} builds the index of the collection when the segment is
 * large enough (ADR-0004) and writes the file. An IVF build changes the row order; {@link #newRow}
 * and {@link #locations} give the final rows. Not thread-safe: the writer owns it.
 */
final class NewSegment {

  private static final VectorKernels KERNELS = VectorKernels.best();

  private final long id;
  private final int dim;
  private final float[] vectors;
  private final String[] ids;
  private final long[] sequences;
  private final byte[][] metadata;
  private final List<Manifest.RecordLocation> locations;
  private final int[] newRows; // row in the written file of each added row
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
    this.newRows = new int[capacity];
  }

  /** Adds the next row. {@code vector} must be prepared for the metric. */
  void add(String recordId, long sequence, float[] vector, byte[] metadataBytes) {
    System.arraycopy(vector, 0, vectors, rows * dim, dim);
    ids[rows] = recordId;
    sequences[rows] = sequence;
    metadata[rows] = metadataBytes;
    locations.add(new Manifest.RecordLocation(recordId, sequence, id, rows));
    newRows[rows] = rows;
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
   * Writes and forces the segment file in {@code dir}, with the index of {@link
   * CollectionOptions#index} when the segment has enough rows. Call it only when rows were added.
   *
   * @return the manifest entry of the new segment
   */
  Manifest.SegmentEntry write(Path dir, CollectionOptions options, Metric metric)
      throws IOException {
    return write(dir, options, metric, () -> false);
  }

  /**
   * Writes the segment without an index, as a flush does: a flush must stay short, because writes
   * wait for it. The merge thread adds the index later (ADR-0004 decision 2).
   */
  Manifest.SegmentEntry writeWithoutIndex(Path dir, CollectionOptions options) throws IOException {
    return writeFile(dir, options, null, null, null);
  }

  /**
   * As {@link #write(Path, CollectionOptions, Metric)}, but the index build stops when {@code
   * cancelled} returns true. An IVF build puts the rows in list order first; {@link #newRow} then
   * gives the row of each added row.
   *
   * @throws java.util.concurrent.CancellationException when the build was cancelled
   */
  Manifest.SegmentEntry write(
      Path dir, CollectionOptions options, Metric metric, BooleanSupplier cancelled)
      throws IOException {
    checkComplete();
    IndexKind kind = options.index();
    if (rows < kind.minRows(options)) {
      return writeFile(dir, options, null, null, pqCodes(options, cancelled));
    }
    return kind.build(this, dir, options, metric, cancelled);
  }

  /** Writes the segment with an HNSW graph (ADR-0004 decisions 3 and 4). */
  Manifest.SegmentEntry writeWithGraph(
      Path dir, CollectionOptions options, Metric metric, BooleanSupplier cancelled)
      throws IOException {
    HnswOptions h = options.hnsw();
    NodeScorer scorer = metric.isDistance() ? this::negativeSquaredDistance : this::dot;
    OnHeapHnswGraph graph =
        HnswBuilder.build(
            rows, scorer, h.m(), h.efConstruction(), HnswBuilder.DEFAULT_SEED, cancelled);
    return writeFile(dir, options, graph, null, pqCodes(options, cancelled));
  }

  /**
   * Writes the segment with IVF lists (ADR-0004 decision 9): k-means on the float32 vectors, then
   * the rows in list order (stable, so rows of one list keep their order), so that each list is one
   * range of rows.
   */
  Manifest.SegmentEntry writeWithLists(
      Path dir, CollectionOptions options, Metric metric, BooleanSupplier cancelled)
      throws IOException {
    boolean spherical = !metric.isDistance();
    int lists = IvfOptions.lists(rows);
    float[] centroids = KMeans.train(vectors, rows, dim, lists, spherical, cancelled);
    int[] assignment = KMeans.assign(vectors, rows, dim, centroids, lists, spherical, cancelled);
    int[] starts = new int[lists + 1];
    for (int list : assignment) {
      starts[list + 1]++;
    }
    for (int i = 0; i < lists; i++) {
      starts[i + 1] += starts[i];
    }
    int[] next = Arrays.copyOf(starts, lists);
    int[] order = new int[rows]; // order[newRow] = added row
    for (int row = 0; row < rows; row++) {
      int to = next[assignment[row]]++;
      order[to] = row;
      newRows[row] = to;
    }
    reorder(order);
    IvfLists ivf = new IvfLists(dim, centroids, starts);
    return writeFile(dir, options, null, ivf, pqCodes(options, cancelled));
  }

  /** The row in the written file of the {@code added}-th added row. */
  int newRow(int added) {
    return newRows[added];
  }

  /** Puts the rows in {@code order}: new row {@code i} is the added row {@code order[i]}. */
  private void reorder(int[] order) {
    float[] v = new float[vectors.length];
    String[] i2 = new String[rows];
    long[] s2 = new long[rows];
    byte[][] m2 = new byte[rows][];
    for (int to = 0; to < rows; to++) {
      int from = order[to];
      System.arraycopy(vectors, from * dim, v, to * dim, dim);
      i2[to] = ids[from];
      s2[to] = sequences[from];
      m2[to] = metadata[from];
    }
    System.arraycopy(v, 0, vectors, 0, v.length);
    System.arraycopy(i2, 0, ids, 0, rows);
    System.arraycopy(s2, 0, sequences, 0, rows);
    System.arraycopy(m2, 0, metadata, 0, rows);
    for (int i = 0; i < locations.size(); i++) {
      Manifest.RecordLocation l = locations.get(i);
      locations.set(i, new Manifest.RecordLocation(l.id(), l.sequence(), l.segment(), newRows[i]));
    }
  }

  private void checkComplete() {
    if (rows == 0 || rows != ids.length) {
      throw new IllegalStateException("added " + rows + " of " + ids.length + " rows");
    }
  }

  /**
   * The PQ codes of the rows, in their final order, when the collection stores PQ codes (ADR-0005
   * decision 7); the merge thread writes them, a flush does not.
   */
  private @Nullable PqCodes pqCodes(CollectionOptions options, BooleanSupplier cancelled) {
    if (!options.storage().pqCodes()) {
      return null;
    }
    return ProductQuantizer.encode(vectors, rows, dim, options.pq().subvectorDims(), cancelled);
  }

  private Manifest.SegmentEntry writeFile(
      Path dir,
      CollectionOptions options,
      @Nullable OnHeapHnswGraph graph,
      @Nullable IvfLists ivf,
      @Nullable PqCodes pq)
      throws IOException {
    checkComplete();
    SegmentWriter.write(
        dir.resolve(Segment.fileName(id)),
        id,
        new SegmentRows(dim, rows, vectors, ids, sequences, metadata),
        new SegmentSections(options.storage().int8Codes(), graph, ivf, pq));
    return new Manifest.SegmentEntry(id, rows, 0, 0);
  }

  private float dot(int a, int b) {
    return KERNELS.dot(vectors, a * dim, vectors, b * dim, dim);
  }

  private float negativeSquaredDistance(int a, int b) {
    return -KERNELS.squareDistance(vectors, a * dim, vectors, b * dim, dim);
  }
}

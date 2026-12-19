package dev.vectordb.storage;

import dev.vectordb.vectorization.VectorKernels;
import java.util.Arrays;
import java.util.Objects;

/**
 * The inverted lists of one segment (ADR-0004 decision 9): one centroid per list, and the rows of
 * each list as one range, because the segment stores its rows in list order. List {@code i} holds
 * the rows from {@code starts[i]} (inclusive) to {@code starts[i + 1]} (exclusive). Immutable after
 * construction; the arrays are copied in and out, so instances are thread-safe.
 */
public final class IvfLists {

  private final int dim;
  private final float[] centroids;
  private final int[] starts;

  /**
   * @param dim the vector dimension
   * @param centroids row-major, {@code lists * dim} values
   * @param starts {@code lists + 1} values from 0 to the row count, not decreasing
   * @throws IllegalArgumentException if the sizes do not match or {@code starts} is not valid
   */
  public IvfLists(int dim, float[] centroids, int[] starts) {
    Objects.requireNonNull(centroids, "centroids");
    Objects.requireNonNull(starts, "starts");
    if (dim < 1 || starts.length < 2 || centroids.length != (long) (starts.length - 1) * dim) {
      throw new IllegalArgumentException(
          "need dim >= 1, at least one list, and lists * dim centroid values");
    }
    if (starts[0] != 0) {
      throw new IllegalArgumentException("the first list must start at row 0");
    }
    for (int i = 1; i < starts.length; i++) {
      if (starts[i] < starts[i - 1]) {
        throw new IllegalArgumentException("list starts must not decrease");
      }
    }
    this.dim = dim;
    this.centroids = centroids.clone();
    this.starts = starts.clone();
  }

  /** Number of lists. */
  public int lists() {
    return starts.length - 1;
  }

  /** Vector dimension. */
  public int dim() {
    return dim;
  }

  /** Number of rows in all lists. */
  public int rows() {
    return starts[starts.length - 1];
  }

  /** First row of list {@code list}. */
  public int start(int list) {
    return starts[list];
  }

  /** The row after the last row of list {@code list}. */
  public int end(int list) {
    return starts[list + 1];
  }

  /**
   * Scores every centroid against {@code query}, as a segment scores its rows: the dot product, or
   * for L2 the negative squared distance. Higher is nearer.
   *
   * @param out receives one score per list; at least {@link #lists} long
   * @throws IllegalArgumentException if {@code query} or {@code out} is too short
   */
  public void scoreCentroids(VectorKernels kernels, float[] query, boolean l2, float[] out) {
    if (query.length < dim || out.length < lists()) {
      throw new IllegalArgumentException("query or out too short");
    }
    for (int list = 0; list < lists(); list++) {
      int offset = list * dim;
      out[list] =
          l2
              ? -kernels.squareDistance(query, 0, centroids, offset, dim)
              : kernels.dot(query, 0, centroids, offset, dim);
    }
  }

  /** A copy of the centroids, row-major. */
  public float[] centroids() {
    return centroids.clone();
  }

  /** A copy of the list starts, with the row count at the end. */
  public int[] starts() {
    return starts.clone();
  }

  /** Bytes of the section in the segment file. */
  long sectionBytes() {
    return 4L + 4L * centroids.length + 4L * starts.length;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof IvfLists other
        && dim == other.dim
        && Arrays.equals(centroids, other.centroids)
        && Arrays.equals(starts, other.starts);
  }

  @Override
  public int hashCode() {
    return 31 * (31 * dim + Arrays.hashCode(centroids)) + Arrays.hashCode(starts);
  }

  @Override
  public String toString() {
    return "IvfLists[lists=" + lists() + ", dim=" + dim + ", rows=" + rows() + "]";
  }
}

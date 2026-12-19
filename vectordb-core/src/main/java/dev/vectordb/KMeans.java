package dev.vectordb;

import dev.vectordb.vectorization.VectorKernels;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * k-means for the IVF lists of a segment (ADR-0004 decision 9), with the defaults of FAISS {@code
 * ClusteringParameters}: the centroids start at {@code k} random rows of a sample of at most {@code
 * 256 * k} rows, Lloyd iterations run {@value #ITERATIONS} times, and an empty list takes half of
 * the largest list (FAISS {@code split_clusters}). Spherical k-means (unit-length centroids,
 * nearest by dot product) is for cosine and dot-product collections, as in pgvector; L2 collections
 * use the squared distance. The seed is fixed, so a build is repeatable.
 *
 * <p>Stateless and thread-safe. Vectors are row-major {@code float[]} arrays.
 */
final class KMeans {

  /** Lloyd iterations (FAISS {@code niter}). */
  static final int ITERATIONS = 25;

  /** Most training rows per centroid (FAISS {@code max_points_per_centroid}). */
  static final int MAX_SAMPLES_PER_LIST = 256;

  /** Seed of the sample and the first centroids (FAISS {@code seed}). */
  static final long SEED = 1234;

  /** Vectors of at most this many dimensions are compared in a plain loop, not a kernel call. */
  private static final int INLINE_MAX_DIM = 8;

  /** Relative change of a split centroid (FAISS {@code EPS}). */
  private static final float SPLIT_EPS = 1f / 1024;

  /** Rows assigned between two checks of the cancellation flag. */
  private static final int CANCEL_CHECK_ROWS = 4096;

  private static final VectorKernels KERNELS = VectorKernels.best();

  private KMeans() {}

  /**
   * Trains {@code k} centroids on {@code rows} vectors with {@value #ITERATIONS} iterations.
   *
   * @param spherical true for unit-length centroids compared by dot product, false for L2
   * @return the centroids, row-major, {@code k * dim} values
   * @throws IllegalArgumentException if {@code k} is not between 1 and {@code rows}
   * @throws CancellationException when {@code cancelled} returned true
   */
  static float[] train(
      float[] vectors, int rows, int dim, int k, boolean spherical, BooleanSupplier cancelled) {
    return train(vectors, rows, dim, k, spherical, ITERATIONS, cancelled);
  }

  /** As {@link #train(float[], int, int, int, boolean, BooleanSupplier)}, with the iterations. */
  static float[] train(
      float[] vectors,
      int rows,
      int dim,
      int k,
      boolean spherical,
      int iterations,
      BooleanSupplier cancelled) {
    if (iterations < 1) {
      throw new IllegalArgumentException("iterations must be at least 1: " + iterations);
    }
    if (k < 1 || k > rows) {
      throw new IllegalArgumentException("k must be between 1 and rows = " + rows + ": " + k);
    }
    SplittableRandom random = new SplittableRandom(SEED);
    int sampleRows = (int) Math.min(rows, (long) k * MAX_SAMPLES_PER_LIST);
    float[] sample = sample(vectors, rows, dim, sampleRows, random);
    float[] centroids = new float[k * dim];
    System.arraycopy(sample, 0, centroids, 0, k * dim); // the sample is in random order
    if (spherical) {
      normalizeAll(centroids, k, dim);
    }
    int[] assignment = new int[sampleRows];
    double[] sums = new double[k * dim];
    int[] counts = new int[k];
    for (int iteration = 0; iteration < iterations; iteration++) {
      assignInto(sample, sampleRows, dim, centroids, k, spherical, assignment, cancelled);
      update(sample, sampleRows, dim, centroids, k, assignment, sums, counts);
      splitEmpty(centroids, k, dim, counts, random);
      if (spherical) {
        normalizeAll(centroids, k, dim);
      }
    }
    return centroids;
  }

  /**
   * The nearest centroid of each of {@code rows} vectors.
   *
   * @throws CancellationException when {@code cancelled} returned true
   */
  static int[] assign(
      float[] vectors,
      int rows,
      int dim,
      float[] centroids,
      int k,
      boolean spherical,
      BooleanSupplier cancelled) {
    int[] assignment = new int[rows];
    assignInto(vectors, rows, dim, centroids, k, spherical, assignment, cancelled);
    return assignment;
  }

  /** {@code n} distinct rows in random order (a partial Fisher-Yates shuffle). */
  private static float[] sample(
      float[] vectors, int rows, int dim, int n, SplittableRandom random) {
    int[] order = new int[rows];
    for (int i = 0; i < rows; i++) {
      order[i] = i;
    }
    float[] out = new float[n * dim];
    for (int i = 0; i < n; i++) {
      int j = i + random.nextInt(rows - i);
      int row = order[j];
      order[j] = order[i];
      order[i] = row;
      System.arraycopy(vectors, row * dim, out, i * dim, dim);
    }
    return out;
  }

  private static void assignInto(
      float[] vectors,
      int rows,
      int dim,
      float[] centroids,
      int k,
      boolean spherical,
      int[] assignment,
      BooleanSupplier cancelled) {
    for (int row = 0; row < rows; row++) {
      if (row % CANCEL_CHECK_ROWS == 0 && cancelled.getAsBoolean()) {
        throw new CancellationException("k-means cancelled");
      }
      assignment[row] = nearest(vectors, row * dim, dim, centroids, k, spherical);
    }
  }

  /** The centroid nearest to the vector at {@code offset}; the lowest index on a tie. */
  static int nearest(
      float[] vectors, int offset, int dim, float[] centroids, int k, boolean spherical) {
    if (dim <= INLINE_MAX_DIM && !spherical) {
      return nearestSmall(vectors, offset, dim, centroids, k);
    }
    int best = 0;
    float bestScore = Float.NEGATIVE_INFINITY;
    for (int c = 0; c < k; c++) {
      float score =
          spherical
              ? KERNELS.dot(vectors, offset, centroids, c * dim, dim)
              : -KERNELS.squareDistance(vectors, offset, centroids, c * dim, dim);
      if (score > bestScore) {
        bestScore = score;
        best = c;
      }
    }
    return best;
  }

  /**
   * {@link #nearest} by L2 for a few dimensions (product-quantization sub-vectors): a plain loop is
   * faster there than one kernel call per centroid.
   */
  private static int nearestSmall(float[] vectors, int offset, int dim, float[] centroids, int k) {
    int best = 0;
    float bestDistance = Float.POSITIVE_INFINITY;
    for (int c = 0, base = 0; c < k; c++, base += dim) {
      float d = 0f;
      for (int j = 0; j < dim; j++) {
        float x = vectors[offset + j] - centroids[base + j];
        d += x * x;
      }
      if (d < bestDistance) {
        bestDistance = d;
        best = c;
      }
    }
    return best;
  }

  /** Moves each centroid to the mean of its rows; a list without rows keeps its centroid. */
  private static void update(
      float[] vectors,
      int rows,
      int dim,
      float[] centroids,
      int k,
      int[] assignment,
      double[] sums,
      int[] counts) {
    Arrays.fill(sums, 0);
    Arrays.fill(counts, 0);
    for (int row = 0; row < rows; row++) {
      int c = assignment[row];
      counts[c]++;
      int base = c * dim;
      int offset = row * dim;
      for (int j = 0; j < dim; j++) {
        sums[base + j] += vectors[offset + j];
      }
    }
    for (int c = 0; c < k; c++) {
      if (counts[c] > 0) {
        int base = c * dim;
        for (int j = 0; j < dim; j++) {
          centroids[base + j] = (float) (sums[base + j] / counts[c]);
        }
      }
    }
  }

  /**
   * Gives each empty list half of a large list, as FAISS {@code split_clusters} does: the list to
   * split is drawn with a probability that grows with its size, and its centroid moves apart in two
   * copies, by {@link #SPLIT_EPS} in opposite directions.
   */
  private static void splitEmpty(
      float[] centroids, int k, int dim, int[] counts, SplittableRandom random) {
    for (int empty = 0; empty < k; empty++) {
      if (counts[empty] != 0) {
        continue;
      }
      int big = pickLarge(counts, random);
      int e = empty * dim;
      int b = big * dim;
      for (int j = 0; j < dim; j++) {
        float sign = j % 2 == 0 ? 1 : -1;
        centroids[e + j] = centroids[b + j] * (1 + sign * SPLIT_EPS);
        centroids[b + j] = centroids[b + j] * (1 - sign * SPLIT_EPS);
      }
      counts[empty] = counts[big] / 2;
      counts[big] -= counts[empty];
    }
  }

  /** A list with more than one row, drawn with probability proportional to its rows minus one. */
  private static int pickLarge(int[] counts, SplittableRandom random) {
    long weights = 0;
    for (int count : counts) {
      weights += Math.max(0, count - 1);
    }
    if (weights <= 0) {
      return largest(counts);
    }
    long target = random.nextLong(weights);
    for (int c = 0; c < counts.length; c++) {
      long w = Math.max(0, counts[c] - 1);
      if (target < w) {
        return c;
      }
      target -= w;
    }
    return largest(counts);
  }

  private static int largest(int[] counts) {
    int best = 0;
    for (int c = 1; c < counts.length; c++) {
      if (counts[c] > counts[best]) {
        best = c;
      }
    }
    return best;
  }

  private static void normalizeAll(float[] centroids, int k, int dim) {
    for (int c = 0; c < k; c++) {
      int base = c * dim;
      double s = 0;
      for (int j = 0; j < dim; j++) {
        s += (double) centroids[base + j] * centroids[base + j];
      }
      if (s > 0) {
        float inv = (float) (1 / Math.sqrt(s));
        for (int j = 0; j < dim; j++) {
          centroids[base + j] *= inv;
        }
      }
    }
  }
}

package dev.vectordb;

import dev.vectordb.vectorization.VectorKernels;

/**
 * Vector arithmetic on flat row-major matrices. The dot products run in {@link VectorKernels#best}
 * (ADR-0010). No allocation in the scoring loop.
 */
final class VectorMath {

  private static final VectorKernels KERNELS = VectorKernels.best();

  private VectorMath() {}

  /** Scales {@code v} to unit length in place. A zero vector stays zero. */
  static void normalizeInPlace(float[] v) {
    double sum = 0.0;
    for (float x : v) {
      sum += (double) x * x;
    }
    if (sum == 0.0) {
      return;
    }
    float inv = (float) (1.0 / Math.sqrt(sum));
    for (int i = 0; i < v.length; i++) {
      v[i] *= inv;
    }
  }

  static float dot(float[] a, float[] b) {
    return KERNELS.dot(a, 0, b, 0, a.length);
  }

  /**
   * Scores {@code count} rows of a row-major matrix against the query, starting at {@code
   * startRow}. Writes one score per row into {@code out[0..count)}.
   *
   * @param queryNormSq squared norm of the (already prepared) query
   * @param sqNorms squared norm of each stored row, used by L2
   */
  static void scoreRows(
      Metric metric,
      float[] query,
      float queryNormSq,
      float[] matrix,
      float[] sqNorms,
      int dim,
      int startRow,
      int count,
      float[] out) {
    boolean distance = metric.isDistance();
    for (int i = 0; i < count; i++) {
      int row = startRow + i;
      float d = KERNELS.dot(query, 0, matrix, row * dim, dim);
      out[i] = distance ? -(sqNorms[row] - 2f * d + queryNormSq) : d;
    }
  }
}

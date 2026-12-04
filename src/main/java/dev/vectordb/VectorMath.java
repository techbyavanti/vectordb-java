package dev.vectordb;

/** Vector arithmetic on flat row-major matrices. No allocation in the scoring loop. */
final class VectorMath {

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
        float s = 0f;
        for (int i = 0; i < a.length; i++) {
            s += a[i] * b[i];
        }
        return s;
    }

    /**
     * Scores {@code count} rows of a row-major matrix against the query, starting at
     * {@code startRow}. Writes one score per row into {@code out[0..count)}.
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
        for (int i = 0; i < count; i++) {
            int row = startRow + i;
            int base = row * dim;
            float d = 0f;
            for (int j = 0; j < dim; j++) {
                d += query[j] * matrix[base + j];
            }
            out[i] = metric == Metric.L2 ? -(sqNorms[row] - 2f * d + queryNormSq) : d;
        }
    }
}

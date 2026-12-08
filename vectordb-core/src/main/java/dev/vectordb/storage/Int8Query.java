package dev.vectordb.storage;

import dev.vectordb.vectorization.ByteQuery;

/**
 * A query prepared for the int8 scan of one segment (ADR-0005, ADR-0010). The dot product with a
 * row of codes {@code c} is {@code constant + scale * sum(weights_j * c_j)}, where the sum is an
 * exact integer.
 *
 * <p>Immutable and thread-safe when the weights array is not changed after creation.
 *
 * @param weights the folded query weights {@code q_j * step_j}, divided by {@code scale} and
 *     rounded to -127..127
 * @param scale the largest absolute weight divided by 127; 0 when all weights are 0
 * @param constant {@code sum(q_j * lo_j)}
 */
public record Int8Query(ByteQuery weights, float scale, float constant) {

  private static final int MAX_WEIGHT = 127;

  /** Quantizes float weights to signed bytes with one scale for all dimensions. */
  public static Int8Query quantize(float[] weights, float constant) {
    float max = 0f;
    for (float w : weights) {
      max = Math.max(max, Math.abs(w));
    }
    byte[] q = new byte[weights.length];
    float scale = max / MAX_WEIGHT;
    if (max > 0f) {
      float inverse = MAX_WEIGHT / max;
      for (int j = 0; j < weights.length; j++) {
        q[j] = (byte) Math.round(weights[j] * inverse);
      }
    }
    return new Int8Query(ByteQuery.of(q), scale, constant);
  }

  /**
   * Largest change of a dot product that the rounding of the weights can cause, for a row whose
   * codes add up to {@code codeSum}: each weight moves by at most half a step of {@code scale}.
   */
  public float maxError(long codeSum) {
    return 0.5f * scale * codeSum;
  }
}

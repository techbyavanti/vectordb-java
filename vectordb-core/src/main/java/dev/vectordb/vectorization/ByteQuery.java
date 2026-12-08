package dev.vectordb.vectorization;

import java.util.Objects;

/**
 * A query quantized to signed bytes, for {@link VectorKernels#dotUint8}.
 *
 * <p>Create it with {@link #of}. The arrays are not copied: the caller makes them and does not
 * change them after this record is created. Instances are immutable when the caller keeps that
 * rule, and then thread-safe.
 *
 * @param values one signed value per dimension, each in -127..127
 * @param shorts the same values as shorts, so that a vectorized loop does not widen them per row
 * @param sum the sum of {@code values}; a kernel can use it to center the unsigned codes
 */
@SuppressWarnings("ArrayRecordComponent") // Two small arrays per query and segment.
public record ByteQuery(byte[] values, short[] shorts, int sum) {

  /**
   * Creates the query and computes its sum.
   *
   * @throws IllegalArgumentException when a value is -128
   */
  public static ByteQuery of(byte[] values) {
    Objects.requireNonNull(values, "values");
    short[] shorts = new short[values.length];
    int sum = 0;
    for (int j = 0; j < values.length; j++) {
      if (values[j] == Byte.MIN_VALUE) {
        throw new IllegalArgumentException("query values must be in -127..127");
      }
      shorts[j] = values[j];
      sum += values[j];
    }
    return new ByteQuery(values, shorts, sum);
  }

  /** Number of dimensions. */
  public int length() {
    return values.length;
  }
}

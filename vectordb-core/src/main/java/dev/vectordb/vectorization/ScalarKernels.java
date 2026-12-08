package dev.vectordb.vectorization;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/**
 * Plain loops. The float loops add the products in index order. The int8 loop multiplies in
 * integers, which is faster than a float multiply per byte (ADR-0010).
 *
 * <p>Stateless and thread-safe.
 */
final class ScalarKernels implements VectorKernels {

  static final ScalarKernels INSTANCE = new ScalarKernels();

  private static final ValueLayout.OfFloat FLOAT =
      ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

  private ScalarKernels() {}

  @Override
  public float dot(float[] a, int aOffset, float[] b, int bOffset, int length) {
    float s = 0f;
    for (int j = 0; j < length; j++) {
      s += a[aOffset + j] * b[bOffset + j];
    }
    return s;
  }

  @Override
  public float squareDistance(float[] a, int aOffset, float[] b, int bOffset, int length) {
    float s = 0f;
    for (int j = 0; j < length; j++) {
      float d = a[aOffset + j] - b[bOffset + j];
      s += d * d;
    }
    return s;
  }

  @Override
  public float dot(float[] query, MemorySegment data, long offset, int length) {
    float s = 0f;
    for (int j = 0; j < length; j++) {
      s += query[j] * data.get(FLOAT, offset + 4L * j);
    }
    return s;
  }

  @Override
  public int dotUint8(ByteQuery query, MemorySegment codes, long offset) {
    byte[] q = query.values();
    int s = 0;
    for (int j = 0; j < q.length; j++) {
      s += q[j] * (codes.get(ValueLayout.JAVA_BYTE, offset + j) & 0xFF);
    }
    return s;
  }
}

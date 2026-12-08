package dev.vectordb.vectorization;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * Loops with the Vector API ({@code jdk.incubator.vector}), as Lucene's {@code
 * PanamaVectorUtilSupport}. {@link KernelLoader} creates this class only when the JVM can read the
 * module, so no other class refers to it by name.
 *
 * <p>Float loops: two accumulators of the preferred width with fused multiply-add, then a scalar
 * tail. Int8 loop (128-bit vectors, which every x86-64 and ARM64 CPU has): the codes are centered
 * to signed bytes ({@code code - 128}, an XOR with 0x80), widened to shorts, and multiplied by the
 * query, which {@link ByteQuery} keeps as shorts. Each product is at most 127 * 128 in magnitude,
 * so the sum of two products fits in a short; the pair sum is widened to ints once. The query sum
 * times 128 restores the uncentered result.
 *
 * <p>Stateless and thread-safe.
 */
final class PanamaKernels implements VectorKernels {

  private static final VectorSpecies<Float> FLOATS = FloatVector.SPECIES_PREFERRED;
  private static final VectorSpecies<Byte> BYTES = ByteVector.SPECIES_128;
  private static final VectorSpecies<Short> SHORTS = ShortVector.SPECIES_128;
  private static final VectorSpecies<Integer> INTS = IntVector.SPECIES_128;
  private static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;
  private static final ValueLayout.OfFloat FLOAT =
      ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ORDER);
  private static final byte SIGN_BIT = (byte) 0x80;

  /** Created by {@link KernelLoader} through reflection. */
  PanamaKernels() {}

  @Override
  public float dot(float[] a, int aOffset, float[] b, int bOffset, int length) {
    int width = FLOATS.length();
    FloatVector acc0 = FloatVector.zero(FLOATS);
    FloatVector acc1 = FloatVector.zero(FLOATS);
    int j = 0;
    for (; j + 2 * width <= length; j += 2 * width) {
      FloatVector a0 = FloatVector.fromArray(FLOATS, a, aOffset + j);
      FloatVector a1 = FloatVector.fromArray(FLOATS, a, aOffset + j + width);
      acc0 = a0.fma(FloatVector.fromArray(FLOATS, b, bOffset + j), acc0);
      acc1 = a1.fma(FloatVector.fromArray(FLOATS, b, bOffset + j + width), acc1);
    }
    float s = acc0.add(acc1).reduceLanes(VectorOperators.ADD);
    for (; j < length; j++) {
      s += a[aOffset + j] * b[bOffset + j];
    }
    return s;
  }

  @Override
  public float squareDistance(float[] a, int aOffset, float[] b, int bOffset, int length) {
    int width = FLOATS.length();
    FloatVector acc0 = FloatVector.zero(FLOATS);
    FloatVector acc1 = FloatVector.zero(FLOATS);
    int j = 0;
    for (; j + 2 * width <= length; j += 2 * width) {
      FloatVector d0 =
          FloatVector.fromArray(FLOATS, a, aOffset + j)
              .sub(FloatVector.fromArray(FLOATS, b, bOffset + j));
      FloatVector d1 =
          FloatVector.fromArray(FLOATS, a, aOffset + j + width)
              .sub(FloatVector.fromArray(FLOATS, b, bOffset + j + width));
      acc0 = d0.fma(d0, acc0);
      acc1 = d1.fma(d1, acc1);
    }
    float s = acc0.add(acc1).reduceLanes(VectorOperators.ADD);
    for (; j < length; j++) {
      float d = a[aOffset + j] - b[bOffset + j];
      s += d * d;
    }
    return s;
  }

  @Override
  public float dot(float[] query, MemorySegment data, long offset, int length) {
    int width = FLOATS.length();
    FloatVector acc0 = FloatVector.zero(FLOATS);
    FloatVector acc1 = FloatVector.zero(FLOATS);
    int j = 0;
    for (; j + 2 * width <= length; j += 2 * width) {
      FloatVector r0 = FloatVector.fromMemorySegment(FLOATS, data, offset + 4L * j, ORDER);
      FloatVector r1 =
          FloatVector.fromMemorySegment(FLOATS, data, offset + 4L * (j + width), ORDER);
      acc0 = FloatVector.fromArray(FLOATS, query, j).fma(r0, acc0);
      acc1 = FloatVector.fromArray(FLOATS, query, j + width).fma(r1, acc1);
    }
    float s = acc0.add(acc1).reduceLanes(VectorOperators.ADD);
    for (; j < length; j++) {
      s += query[j] * data.get(FLOAT, offset + 4L * j);
    }
    return s;
  }

  @Override
  public int dotUint8(ByteQuery query, MemorySegment codes, long offset) {
    byte[] q = query.values();
    short[] wide = query.shorts();
    int length = q.length;
    int step = BYTES.length();
    int half = SHORTS.length();
    IntVector acc0 = IntVector.zero(INTS);
    IntVector acc1 = IntVector.zero(INTS);
    int j = 0;
    for (; j + step <= length; j += step) {
      ByteVector centered =
          ByteVector.fromMemorySegment(BYTES, codes, offset + j, ORDER)
              .lanewise(VectorOperators.XOR, SIGN_BIT);
      ShortVector low = widen(centered, 0).mul(ShortVector.fromArray(SHORTS, wide, j));
      ShortVector high = widen(centered, 1).mul(ShortVector.fromArray(SHORTS, wide, j + half));
      ShortVector pairs = low.add(high);
      acc0 = acc0.add(pairs.convertShape(VectorOperators.S2I, INTS, 0));
      acc1 = acc1.add(pairs.convertShape(VectorOperators.S2I, INTS, 1));
    }
    int s = acc0.add(acc1).reduceLanes(VectorOperators.ADD);
    for (; j < length; j++) {
      s += q[j] * ((codes.get(ValueLayout.JAVA_BYTE, offset + j) & 0xFF) - 128);
    }
    return s + 128 * query.sum(); // sum(q * (c - 128)) + 128 * sum(q) = sum(q * c)
  }

  /** Half {@code part} (0 or 1) of 16 signed bytes as 8 shorts. */
  private static ShortVector widen(ByteVector v, int part) {
    return (ShortVector) v.convertShape(VectorOperators.B2S, SHORTS, part);
  }
}

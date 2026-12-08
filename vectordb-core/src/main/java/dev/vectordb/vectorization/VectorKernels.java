package dev.vectordb.vectorization;

import java.lang.foreign.MemorySegment;
import java.util.Optional;

/**
 * The inner loops of vector scoring (ADR-0010).
 *
 * <p>Float32 rows in a {@link MemorySegment} are little-endian, as segment files store them. A
 * float result can differ from {@link #scalar()} in the last bits, because a vectorized loop adds
 * the products in another order. An integer result is exact in every implementation.
 *
 * <p>Implementations are stateless and thread-safe. The methods do not check their bounds beyond
 * the checks of arrays and memory segments; callers pass valid offsets and lengths.
 */
public interface VectorKernels {

  /** The fastest implementation that this JVM supports; selected once. */
  static VectorKernels best() {
    return KernelLoader.BEST;
  }

  /** The scalar implementation: plain loops, the same on every JVM. */
  static VectorKernels scalar() {
    return ScalarKernels.INSTANCE;
  }

  /**
   * The Vector API implementation, or empty when the JVM cannot read {@code jdk.incubator.vector}.
   */
  static Optional<VectorKernels> vectorized() {
    return KernelLoader.VECTORIZED;
  }

  /** Dot product of {@code a[aOffset..aOffset+length)} and {@code b[bOffset..bOffset+length)}. */
  float dot(float[] a, int aOffset, float[] b, int bOffset, int length);

  /** Squared L2 distance between two ranges of float arrays. */
  float squareDistance(float[] a, int aOffset, float[] b, int bOffset, int length);

  /**
   * Dot product of {@code query[0..length)} and {@code length} little-endian floats at byte offset
   * {@code offset} of {@code data}.
   */
  float dot(float[] query, MemorySegment data, long offset, int length);

  /**
   * Exact integer dot product of a signed byte query and {@code query.length()} unsigned byte codes
   * (0..255) at byte offset {@code offset} of {@code codes}. The result does not overflow for up to
   * 65,000 dimensions.
   */
  int dotUint8(ByteQuery query, MemorySegment codes, long offset);
}

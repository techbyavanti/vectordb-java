package dev.vectordb.vectorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Both kernel sets against double-precision references, for lengths with and without a tail. */
class VectorKernelsTest {

  private static final int[] LENGTHS = {1, 3, 7, 8, 15, 16, 17, 31, 33, 64, 100, 128, 768, 769};
  private static final ValueLayout.OfFloat FLOAT_LE =
      ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

  /** The tests run with --add-modules jdk.incubator.vector (parent pom), so both sets exist. */
  private static List<VectorKernels> all() {
    return List.of(VectorKernels.scalar(), VectorKernels.vectorized().orElseThrow());
  }

  @Test
  void bestIsTheVectorizedSetWhenTheModuleIsReadable() {
    assertTrue(VectorKernels.vectorized().isPresent());
    assertSame(VectorKernels.vectorized().orElseThrow(), VectorKernels.best());
  }

  @Test
  void uint8DotProductIsExactInBothSets() {
    Random rnd = new Random(11);
    try (Arena arena = Arena.ofConfined()) {
      for (int length : LENGTHS) {
        byte[] q = new byte[length];
        MemorySegment codes = arena.allocate(length + 5L);
        for (int j = 0; j < length; j++) {
          q[j] = (byte) (rnd.nextInt(255) - 127);
          codes.set(ValueLayout.JAVA_BYTE, 5L + j, (byte) rnd.nextInt(256));
        }
        q[0] = 127; // the extremes: 127 * 255 and -127 * 255
        codes.set(ValueLayout.JAVA_BYTE, 5L, (byte) 255);
        long want = 0;
        for (int j = 0; j < length; j++) {
          want += (long) q[j] * (codes.get(ValueLayout.JAVA_BYTE, 5L + j) & 0xFF);
        }
        for (VectorKernels k : all()) {
          assertEquals(want, k.dotUint8(ByteQuery.of(q), codes, 5L), k + " length " + length);
        }
      }
    }
  }

  @Test
  void uint8DotProductOfTheLargestValuesDoesNotOverflow() {
    int length = 768;
    byte[] q = new byte[length];
    Arrays.fill(q, (byte) -127);
    try (Arena arena = Arena.ofConfined()) {
      MemorySegment codes = arena.allocate(length);
      codes.fill((byte) 255);
      for (VectorKernels k : all()) {
        assertEquals(-127 * 255 * length, k.dotUint8(ByteQuery.of(q), codes, 0), k.toString());
      }
    }
  }

  @Test
  void floatKernelsMatchADoubleReference() {
    Random rnd = new Random(12);
    try (Arena arena = Arena.ofConfined()) {
      for (int length : LENGTHS) {
        float[] a = gaussian(rnd, length + 3);
        float[] b = gaussian(rnd, length + 2);
        MemorySegment data = arena.allocate(4L * length + 8);
        for (int j = 0; j < length; j++) {
          data.set(FLOAT_LE, 8 + 4L * j, b[2 + j]);
        }
        double dot = 0;
        double dist = 0;
        for (int j = 0; j < length; j++) {
          dot += (double) a[3 + j] * b[2 + j];
          double d = (double) a[3 + j] - b[2 + j];
          dist += d * d;
        }
        float[] q = Arrays.copyOfRange(a, 3, 3 + length);
        double tolerance = 1e-5 * length;
        for (VectorKernels k : all()) {
          String m = k + " length " + length;
          assertEquals(dot, k.dot(a, 3, b, 2, length), tolerance, m);
          assertEquals(dist, k.squareDistance(a, 3, b, 2, length), tolerance, m);
          assertEquals(dot, k.dot(q, data, 8, length), tolerance, m);
        }
      }
    }
  }

  @Test
  void byteQueryRejectsMinus128() {
    assertThrows(IllegalArgumentException.class, () -> ByteQuery.of(new byte[] {1, -128}));
  }

  private static float[] gaussian(Random rnd, int n) {
    float[] v = new float[n];
    for (int i = 0; i < n; i++) {
      v[i] = (float) rnd.nextGaussian();
    }
    return v;
  }
}

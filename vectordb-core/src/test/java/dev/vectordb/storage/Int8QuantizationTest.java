package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Int8QuantizationTest {

  @TempDir Path dir;

  private static final int DIM = 6;
  private static final int ROWS = 2000;

  /** Dimension j has scale 10^(j - 2): ranges from 0.01 to 1000. */
  private static float[] mixedRanges(Random rnd, int rows) {
    float[] v = new float[rows * DIM];
    for (int r = 0; r < rows; r++) {
      for (int j = 0; j < DIM; j++) {
        v[r * DIM + j] = (float) (rnd.nextGaussian() * Math.pow(10, j - 2));
      }
    }
    return v;
  }

  @Test
  void rangesArePerDimensionAndErrorIsAtMostHalfAStep() {
    float[] v = mixedRanges(new Random(1), ROWS);
    Int8Quantizer.Params p = Int8Quantizer.train(v, ROWS, DIM);
    for (int j = 1; j < DIM; j++) {
      assertTrue(p.step()[j] > 5 * p.step()[j - 1], "each dimension has its own range");
    }
    int clipped = 0;
    for (int r = 0; r < ROWS; r++) {
      for (int j = 0; j < DIM; j++) {
        float x = v[r * DIM + j];
        float hi = p.lo()[j] + 255 * p.step()[j];
        int code = Int8Quantizer.encode(x, p, j);
        float back = Int8Quantizer.decode(code, p, j);
        if (x < p.lo()[j] || x > hi) {
          clipped++;
          assertTrue(code == 0 || code == 255, "outside the range: clipped");
        } else {
          assertTrue(Math.abs(back - x) <= p.step()[j] / 2 * 1.001f, "rounding error");
        }
      }
    }
    // 0.1% per tail: about 0.2% of the values, with ties at the quantile itself.
    assertTrue(clipped <= 0.003 * ROWS * DIM, "clipped " + clipped);
  }

  @Test
  void constantDimensionDecodesExactly() {
    float[] v = new float[10 * 2];
    for (int r = 0; r < 10; r++) {
      v[r * 2] = 3.5f;
      v[r * 2 + 1] = r;
    }
    Int8Quantizer.Params p = Int8Quantizer.train(v, 10, 2);
    assertEquals(0f, p.step()[0]);
    assertEquals(3.5f, Int8Quantizer.decode(Int8Quantizer.encode(3.5f, p, 0), p, 0));
  }

  private Path writeInt8(float[] v, int rows) throws IOException {
    String[] ids = new String[rows];
    long[] seqs = new long[rows];
    byte[][] meta = new byte[rows][];
    for (int r = 0; r < rows; r++) {
      ids[r] = "r" + r;
      seqs[r] = r + 1L;
      meta[r] = MetadataCodec.encode(Map.of());
    }
    Path file = dir.resolve(SegmentFormat.fileName(1));
    SegmentWriter.write(file, 1, DIM, rows, v, ids, seqs, meta, true);
    return file;
  }

  /**
   * Int8 scores equal the scores of the decoded vectors (an independent computation), within the
   * error bound of the 8-bit query.
   */
  @Test
  void int8ScoresEqualScoresOfDecodedVectors() throws IOException {
    float[] v = mixedRanges(new Random(2), ROWS);
    Int8Quantizer.Params p = Int8Quantizer.train(v, ROWS, DIM);
    float[] q = {0.5f, -2f, 1f, 0.01f, -0.002f, 0.0003f};
    double qq = 0;
    for (float x : q) {
      qq += (double) x * x;
    }
    float[] dot = new float[ROWS];
    float[] l2 = new float[ROWS];
    Int8Query prepared;
    try (Segment s = Segment.open(writeInt8(v, ROWS), 1)) {
      assertTrue(s.hasCodes());
      prepared = s.prepareInt8(q);
      s.scoreRowsInt8(prepared, (float) qq, false, 0, ROWS, dot);
      s.scoreRowsInt8(prepared, (float) qq, true, 0, ROWS, l2);
    }
    for (int r = 0; r < ROWS; r++) {
      double d = 0;
      double dist = 0;
      long codeSum = 0;
      for (int j = 0; j < DIM; j++) {
        int code = Int8Quantizer.encode(v[r * DIM + j], p, j);
        double x = Int8Quantizer.decode(code, p, j);
        d += q[j] * x;
        dist += (q[j] - x) * (q[j] - x);
        codeSum += code;
      }
      double bound = prepared.maxError(codeSum);
      assertEquals(d, dot[r], bound + 1e-3 * Math.max(1, Math.abs(d)), "dot row " + r);
      assertEquals(-dist, l2[r], 2 * bound + 1e-3 * Math.max(1, dist), "l2 row " + r);
    }
  }

  /** Plan acceptance: the scanned vector data is 4 times smaller than float32. */
  @Test
  void codesAreAQuarterOfTheFloatData() throws IOException {
    float[] v = mixedRanges(new Random(3), ROWS);
    try (Segment s = Segment.open(writeInt8(v, ROWS), 1)) {
      assertEquals((long) ROWS * DIM, s.codeBytes());
      assertEquals(4L * ROWS * DIM, 4 * s.codeBytes(), "float32 data is rows * dim * 4 bytes");
    }
  }

  @Test
  void floatSegmentHasNoCodes() throws IOException {
    Path file = dir.resolve("f.seg");
    SegmentWriter.write(
        file, 2, DIM, 1, new float[DIM], new String[] {"a"}, new long[] {1}, new byte[][] {{}});
    try (Segment s = Segment.open(file, 2)) {
      assertFalse(s.hasCodes());
      assertEquals(0, s.codeBytes());
    }
  }

  @Test
  void aChangedCodeByteIsDetected() throws IOException {
    float[] v = mixedRanges(new Random(4), 100);
    Path file = writeInt8(v, 100);
    byte[] bytes = Files.readAllBytes(file);
    bytes[bytes.length - 16 - 7] ^= 0x01; // inside the codes, just before the footer
    Files.write(file, bytes);
    assertThrows(CorruptFileException.class, () -> Segment.open(file, 1).close());
  }
}

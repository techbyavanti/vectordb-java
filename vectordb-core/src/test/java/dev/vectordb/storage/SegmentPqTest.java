package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The PQ section of a segment file and its scan (ADR-0005 decision 8). */
class SegmentPqTest {

  private static final int ROWS = 300;
  private static final int DIM = 10; // not a multiple of the 3 sub-vectors: sizes 3, 3, 4
  private static final int SUBSPACES = 3;
  private static final int CENTROIDS = 16;

  @TempDir Path dir;

  private final Random rnd = new Random(21);
  private final float[] vectors = new float[ROWS * DIM];
  private final String[] ids = new String[ROWS];
  private final long[] seqs = new long[ROWS];
  private final byte[][] meta = new byte[ROWS][];
  private final float[] books = new float[CENTROIDS * DIM];
  private final byte[] codes = new byte[ROWS * SUBSPACES];

  SegmentPqTest() {
    for (int i = 0; i < vectors.length; i++) {
      vectors[i] = (float) rnd.nextGaussian();
    }
    for (int i = 0; i < books.length; i++) {
      books[i] = (float) rnd.nextGaussian();
    }
    for (int i = 0; i < codes.length; i++) {
      codes[i] = (byte) rnd.nextInt(CENTROIDS);
    }
    for (int r = 0; r < ROWS; r++) {
      ids[r] = "id-" + r;
      seqs[r] = r + 1L;
      meta[r] = MetadataCodec.encode(Map.of());
    }
  }

  private PqCodes pq() {
    return new PqCodes(DIM, SUBSPACES, CENTROIDS, books, codes);
  }

  /** The vector that the codes of {@code row} stand for. */
  private float[] decode(int row) {
    float[] v = new float[DIM];
    for (int m = 0; m < SUBSPACES; m++) {
      int from = PqCodes.offset(m, DIM, SUBSPACES);
      int size = PqCodes.offset(m + 1, DIM, SUBSPACES) - from;
      int code = Byte.toUnsignedInt(codes[row * SUBSPACES + m]);
      System.arraycopy(books, CENTROIDS * from + code * size, v, from, size);
    }
    return v;
  }

  private Segment open(long id) throws IOException {
    Path file = dir.resolve(Segment.fileName(id));
    SegmentWriter.write(
        file,
        id,
        new SegmentRows(DIM, ROWS, vectors, ids, seqs, meta),
        new SegmentSections(false, null, null, pq()));
    return Segment.open(file, id);
  }

  @Test
  void theScoreOfACodeIsTheExactScoreOfItsDecodedVector() throws IOException {
    try (Segment s = open(1)) {
      assertTrue(s.hasCodes());
      assertTrue(s.hasPqCodes());
      assertEquals((long) ROWS * SUBSPACES, s.codeBytes());
      float[] query = new float[DIM];
      for (int j = 0; j < DIM; j++) {
        query[j] = (float) rnd.nextGaussian();
      }
      for (boolean l2 : new boolean[] {false, true}) {
        float[] out = new float[ROWS];
        Objects.requireNonNull(s.codeScan(query, 0f, l2)).scoreRows(0, ROWS, out);
        for (int r = 0; r < ROWS; r++) {
          float[] x = decode(r);
          double want = 0;
          for (int j = 0; j < DIM; j++) {
            want += l2 ? -(query[j] - x[j]) * (query[j] - x[j]) : query[j] * x[j];
          }
          assertEquals(want, out[r], 1e-4, (l2 ? "L2" : "dot") + " row " + r);
        }
      }
    }
  }

  @Test
  void aScanFromAnyRowGivesTheSameScores() throws IOException {
    try (Segment s = open(2)) {
      float[] query = {1, -1, 0.5f, 0, 2, 0, 0, 1, -2, 0.25f};
      CodeScan scan = Objects.requireNonNull(s.codeScan(query, 0f, false));
      float[] all = new float[ROWS];
      scan.scoreRows(0, ROWS, all);
      float[] part = new float[7];
      scan.scoreRows(257, 7, part); // crosses a block of 256 rows
      for (int i = 0; i < 7; i++) {
        assertEquals(all[257 + i], part[i]);
      }
    }
  }

  @Test
  void aSegmentWithoutCodesHasNoScan() throws IOException {
    Path file = dir.resolve(Segment.fileName(3));
    SegmentWriter.write(file, 3, DIM, ROWS, vectors, ids, seqs, meta);
    try (Segment s = Segment.open(file, 3)) {
      assertFalse(s.hasCodes());
      assertEquals(null, s.codeScan(new float[DIM], 0f, false));
    }
  }

  @Test
  void subVectorSizesDifferByAtMostOne() {
    int[] sizes = new int[SUBSPACES];
    for (int m = 0; m < SUBSPACES; m++) {
      sizes[m] = PqCodes.offset(m + 1, DIM, SUBSPACES) - PqCodes.offset(m, DIM, SUBSPACES);
    }
    assertEquals(3, sizes[0]);
    assertEquals(3, sizes[1]);
    assertEquals(4, sizes[2]);
  }

  @Test
  void rejectsCodesThatDoNotMatch() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PqCodes(DIM, SUBSPACES, 257, new float[257 * DIM], new byte[SUBSPACES]));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PqCodes(DIM, SUBSPACES, CENTROIDS, new float[5], new byte[SUBSPACES]));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PqCodes(DIM, SUBSPACES, CENTROIDS, books, new byte[SUBSPACES + 1]));
  }
}

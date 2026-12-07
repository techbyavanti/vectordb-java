package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SegmentTest {

  @TempDir Path dir;

  private static final int DIM = 7;
  private static final int ROWS = 300;

  private float[] vectors = new float[0];
  private String[] ids = new String[0];
  private long[] seqs = new long[0];
  private byte[][] meta = new byte[0][];

  private Path writeSegment(long id) throws IOException {
    Random rnd = new Random(42);
    vectors = new float[ROWS * DIM];
    for (int i = 0; i < vectors.length; i++) {
      vectors[i] = (float) rnd.nextGaussian();
    }
    ids = new String[ROWS];
    seqs = new long[ROWS];
    meta = new byte[ROWS][];
    for (int r = 0; r < ROWS; r++) {
      ids[r] = "doc-" + r + (r % 7 == 0 ? "-é中" : ""); // multi-byte UTF-8 too
      seqs[r] = 1000L + r;
      meta[r] = MetadataCodec.encode(r % 3 == 0 ? Map.of() : Map.of("row", r));
    }
    Path file = dir.resolve(SegmentFormat.fileName(id));
    SegmentWriter.write(file, id, DIM, ROWS, vectors, ids, seqs, meta);
    return file;
  }

  @Test
  void roundTripsEveryField() throws IOException {
    Path file = writeSegment(5);
    try (Segment s = Segment.open(file, 5)) {
      assertEquals(ROWS, s.rows());
      assertEquals(DIM, s.dim());
      for (int r = 0; r < ROWS; r++) {
        assertEquals(ids[r], s.recordId(r));
        assertEquals(seqs[r], s.sequence(r));
        assertArrayEquals(meta[r], s.metadataBytes(r));
        float[] expected = new float[DIM];
        System.arraycopy(vectors, r * DIM, expected, 0, DIM);
        assertArrayEquals(expected, s.vector(r));
      }
    }
  }

  @Test
  void vectorDataStartsOnA4096ByteBoundary() throws IOException {
    Path file = writeSegment(1);
    try (Segment s = Segment.open(file, 1)) {
      float[] first = s.vector(0);
      assertEquals(vectors[0], first[0]);
    }
    assertEquals(0, SegmentFormat.DATA_ALIGN % 4096);
  }

  /** Scores must equal an independent double-precision computation (oracle). */
  @Test
  void scoresMatchBruteForce() throws IOException {
    Path file = writeSegment(2);
    float[] q = {0.3f, -1f, 2f, 0f, 0.5f, -0.25f, 1f};
    float qq = 0;
    for (float x : q) {
      qq += x * x;
    }
    float[] dot = new float[ROWS];
    float[] l2 = new float[ROWS];
    try (Segment s = Segment.open(file, 2)) {
      s.scoreRows(q, qq, false, 0, ROWS, dot);
      s.scoreRows(q, qq, true, 0, ROWS, l2);
      float[] tail = new float[10];
      s.scoreRows(q, qq, false, ROWS - 10, 10, tail);
      assertEquals(dot[ROWS - 1], tail[9]);
    }
    for (int r = 0; r < ROWS; r++) {
      double d = 0;
      double dist = 0;
      for (int j = 0; j < DIM; j++) {
        d += (double) q[j] * vectors[r * DIM + j];
        double diff = (double) q[j] - vectors[r * DIM + j];
        dist += diff * diff;
      }
      assertEquals(d, dot[r], 1e-4);
      assertEquals(-dist, l2[r], 1e-3);
    }
  }

  @Test
  void emptySegmentIsValid() throws IOException {
    Path file = dir.resolve("empty.seg");
    SegmentWriter.write(file, 9, 4, 0, new float[0], new String[0], new long[0], new byte[0][]);
    try (Segment s = Segment.open(file, 9)) {
      assertEquals(0, s.rows());
    }
  }

  /** Any changed byte, anywhere in the file, must be detected at open. */
  @Test
  void everyFlippedByteIsDetected() throws IOException {
    Path file = writeSegment(3);
    byte[] good = Files.readAllBytes(file);
    Path bad = dir.resolve("bad.seg");
    for (int i = 0; i < good.length; i += (i < 4096 ? 1 : 97)) {
      byte[] copy = good.clone();
      copy[i] ^= 0x10;
      Files.write(bad, copy);
      assertThrows(CorruptFileException.class, () -> Segment.open(bad, 3).close(), "byte " + i);
    }
  }

  @Test
  void truncatedFileIsDetected() throws IOException {
    Path file = writeSegment(3);
    byte[] good = Files.readAllBytes(file);
    Files.write(file, java.util.Arrays.copyOf(good, good.length - 1));
    assertThrows(CorruptFileException.class, () -> Segment.open(file, 3).close());
  }

  @Test
  void wrongSegmentIdIsDetected() throws IOException {
    Path file = writeSegment(4);
    assertThrows(CorruptFileException.class, () -> Segment.open(file, 99).close());
  }

  @Test
  void readAfterCloseFailsSafely() throws IOException {
    Path file = writeSegment(6);
    Segment s = Segment.open(file, 6);
    s.close();
    assertThrows(IllegalStateException.class, () -> s.sequence(0));
  }

  @Test
  void writerRefusesToOverwrite() throws IOException {
    Path file = writeSegment(7);
    assertThrows(
        FileAlreadyExistsException.class,
        () -> SegmentWriter.write(file, 7, DIM, ROWS, vectors, ids, seqs, meta));
  }

  @Test
  void deletedRowGenerationsAreImmutableAndRoundTrip() throws IOException {
    DeletedRows g0 = DeletedRows.none(130);
    DeletedRows g1 = g0.with(new int[] {0, 64, 129, 64});
    assertEquals(0, g0.count());
    assertEquals(3, g1.count());
    assertTrue(g1.isDeleted(129));
    assertFalse(g0.isDeleted(129));
    g1.write(dir, 8, 1);
    assertEquals(g1, DeletedRows.read(dir, 8, 1, 130));
    assertThrows(FileAlreadyExistsException.class, () -> g1.write(dir, 8, 1));
    assertThrows(IllegalArgumentException.class, () -> g1.with(new int[] {130}));
  }

  @Test
  void deletedRowsCorruptionIsDetected() throws IOException {
    Path file = DeletedRows.none(100).with(new int[] {5}).write(dir, 8, 2);
    byte[] good = Files.readAllBytes(file);
    for (int i = 0; i < good.length; i++) {
      byte[] copy = good.clone();
      copy[i] ^= 0x01;
      Files.write(file, copy);
      assertThrows(CorruptFileException.class, () -> DeletedRows.read(dir, 8, 2, 100));
    }
    // A file renamed to another segment's name: the header no longer matches the manifest.
    Files.write(dir.resolve(DeletedRows.fileName(9, 2)), good);
    assertThrows(CorruptFileException.class, () -> DeletedRows.read(dir, 9, 2, 100));
  }
}

package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.vectordb.vectorization.VectorKernels;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The IVF section of a segment file (ADR-0004 decision 9). */
class SegmentIvfTest {

  private static final int ROWS = 100;
  private static final int DIM = 4;

  @TempDir Path dir;

  private final float[] vectors = new float[ROWS * DIM];
  private final String[] ids = new String[ROWS];
  private final long[] seqs = new long[ROWS];
  private final byte[][] meta = new byte[ROWS][];

  SegmentIvfTest() {
    Random rnd = new Random(11);
    for (int i = 0; i < vectors.length; i++) {
      vectors[i] = (float) rnd.nextGaussian();
    }
    for (int r = 0; r < ROWS; r++) {
      ids[r] = "id-" + r;
      seqs[r] = r + 1L;
      meta[r] = MetadataCodec.encode(Map.of());
    }
  }

  private static IvfLists lists() {
    float[] centroids = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
    return new IvfLists(DIM, centroids, new int[] {0, 30, 30, ROWS});
  }

  private Path write(long id, @Nullable IvfLists ivf, boolean int8) throws IOException {
    Path file = dir.resolve(Segment.fileName(id));
    SegmentWriter.write(file, id, DIM, ROWS, vectors, ids, seqs, meta, int8, null, ivf);
    return file;
  }

  @Test
  void storedListsEqualTheWrittenLists() throws IOException {
    for (boolean int8 : new boolean[] {false, true}) {
      long id = int8 ? 2 : 1;
      try (Segment s = Segment.open(write(id, lists(), int8), id)) {
        IvfLists stored = Objects.requireNonNull(s.ivf());
        assertEquals(lists(), stored);
        assertEquals(30, stored.start(2));
        assertEquals(ROWS, stored.end(2));
        assertEquals(0, stored.end(1) - stored.start(1), "an empty list is allowed");
        for (int r = 0; r < ROWS; r++) {
          assertArrayEquals(
              Arrays.copyOfRange(vectors, r * DIM, (r + 1) * DIM), s.vector(r), "row " + r);
        }
      }
    }
  }

  @Test
  void aSegmentWithoutListsHasNone() throws IOException {
    try (Segment s = Segment.open(write(3, null, false), 3)) {
      assertNull(s.ivf());
    }
  }

  @Test
  void centroidScoresUseTheMetric() {
    IvfLists ivf = lists();
    float[] out = new float[3];
    float[] query = {2, 0, 0, 0};
    ivf.scoreCentroids(VectorKernels.best(), query, false, out);
    assertArrayEquals(new float[] {2, 0, 0}, out);
    ivf.scoreCentroids(VectorKernels.best(), query, true, out);
    assertArrayEquals(new float[] {-1, -5, -5}, out);
  }

  @Test
  void rejectsListsThatDoNotMatchTheSegment() {
    IvfLists fewer = new IvfLists(DIM, new float[DIM], new int[] {0, ROWS - 1});
    assertThrows(IllegalArgumentException.class, () -> write(4, fewer, false));
  }

  @Test
  void rejectsInvalidLists() {
    assertThrows(
        IllegalArgumentException.class, () -> new IvfLists(DIM, new float[DIM], new int[] {1, 5}));
    assertThrows(
        IllegalArgumentException.class,
        () -> new IvfLists(DIM, new float[2 * DIM], new int[] {0, 5, 3}));
    assertThrows(
        IllegalArgumentException.class, () -> new IvfLists(DIM, new float[3], new int[] {0, 5}));
  }
}

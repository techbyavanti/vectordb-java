package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.vectordb.index.HnswBuilder;
import dev.vectordb.index.HnswGraph;
import dev.vectordb.index.HnswSearcher;
import dev.vectordb.index.OnHeapHnswGraph;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Random;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SegmentGraphTest {

  @TempDir Path dir;

  private static final int ROWS = 3000;
  private static final int DIM = 16;

  private final float[] vectors = new float[ROWS * DIM];
  private final String[] ids = new String[ROWS];
  private final long[] seqs = new long[ROWS];
  private final byte[][] meta = new byte[ROWS][];

  SegmentGraphTest() {
    Random rnd = new Random(5);
    for (int i = 0; i < vectors.length; i++) {
      vectors[i] = (float) rnd.nextGaussian();
    }
    for (int r = 0; r < ROWS; r++) {
      ids[r] = "id-" + r;
      seqs[r] = r + 1L;
      meta[r] = MetadataCodec.encode(java.util.Map.of());
    }
  }

  private float dot(int a, int b) {
    float s = 0;
    for (int j = 0; j < DIM; j++) {
      s += vectors[a * DIM + j] * vectors[b * DIM + j];
    }
    return s;
  }

  private Path write(long id, @Nullable OnHeapHnswGraph graph, boolean int8) throws IOException {
    Path file = dir.resolve(Segment.fileName(id));
    SegmentWriter.write(file, id, DIM, ROWS, vectors, ids, seqs, meta, int8, graph);
    return file;
  }

  @Test
  void storedGraphEqualsTheBuiltGraph() throws IOException {
    OnHeapHnswGraph built = HnswBuilder.build(ROWS, this::dot, 8, 64, 42);
    for (boolean int8 : new boolean[] {false, true}) {
      long id = int8 ? 2 : 1;
      try (Segment s = Segment.open(write(id, built, int8), id)) {
        HnswGraph stored = Objects.requireNonNull(s.graph());
        assertEquals(built.topLevel(), stored.topLevel());
        assertEquals(built.entryNode(), stored.entryNode());
        assertEquals(built.maxConnections(), stored.maxConnections());
        int[] a = new int[16];
        int[] b = new int[16];
        for (int level = 0; level <= built.topLevel(); level++) {
          for (int node : built.nodesOnLevel(level)) {
            int n = built.neighbors(level, node, a);
            assertEquals(n, stored.neighbors(level, node, b), "level " + level + " node " + node);
            assertArrayEquals(Arrays.copyOf(a, n), Arrays.copyOf(b, n));
          }
        }
        float[] q = Arrays.copyOfRange(vectors, 7 * DIM, 8 * DIM);
        HnswSearcher.Result onHeap =
            HnswSearcher.search(built, node -> s.score(q, 0f, false, node), null, 10, 50);
        HnswSearcher.Result mapped =
            HnswSearcher.search(stored, node -> s.score(q, 0f, false, node), null, 10, 50);
        assertArrayEquals(onHeap.nodes(), mapped.nodes());
        assertEquals(7, mapped.nodes()[0], "a row finds itself first");
      }
    }
  }

  @Test
  void segmentWithoutGraphHasNone() throws IOException {
    try (Segment s = Segment.open(write(3, null, false), 3)) {
      assertNull(s.graph());
    }
  }

  @Test
  void changedByteInTheGraphIsDetected() throws IOException {
    OnHeapHnswGraph built = HnswBuilder.build(ROWS, this::dot, 8, 64, 42);
    Path file = write(4, built, false);
    long graphOffset = Files.size(file) - 16 - 4L * ROWS; // inside the level-0 slots
    byte[] bytes = Files.readAllBytes(file);
    bytes[(int) graphOffset] ^= 0x01;
    Files.write(file, bytes);
    assertThrows(CorruptFileException.class, () -> Segment.open(file, 4));
  }
}

package dev.vectordb.bench;

import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Cost of scoring all rows of a memory-mapped segment ({@code MemorySegment}) compared with the
 * same loop over a heap {@code float[]}. Both compute dot products for one query.
 *
 * <pre>
 * java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench
 * </pre>
 *
 * <p>JMH state with {@code Scope.Benchmark}: set up once, then only read by the benchmark threads.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 3)
@Measurement(iterations = 5, time = 3)
@Fork(
    value = 1,
    jvmArgsAppend = {"-Xmx4g", "--enable-native-access=ALL-UNNAMED"})
@State(Scope.Benchmark)
public class SegmentScanBench {

  @Param({"100000"})
  public int rows;

  @Param({"128", "768"})
  public int dim;

  private float[] heap = new float[0];
  private float[] query = new float[0];
  private float[] out = new float[0];
  private Path dir = Path.of(".");
  private Segment segment;
  private Segment int8Segment;
  private float[] prepared = new float[0];

  @Setup(Level.Trial)
  public void setup() throws IOException {
    Random rnd = new Random(7);
    heap = new float[rows * dim];
    for (int i = 0; i < heap.length; i++) {
      heap[i] = (float) rnd.nextGaussian();
    }
    query = new float[dim];
    for (int j = 0; j < dim; j++) {
      query[j] = (float) rnd.nextGaussian();
    }
    out = new float[rows];
    String[] ids = new String[rows];
    long[] seqs = new long[rows];
    byte[][] meta = new byte[rows][];
    byte[] empty = MetadataCodec.encode(Map.of());
    for (int r = 0; r < rows; r++) {
      ids[r] = Integer.toString(r);
      seqs[r] = r + 1L;
      meta[r] = empty;
    }
    dir = Files.createTempDirectory("segbench");
    Path file = dir.resolve("seg_1.seg");
    SegmentWriter.write(file, 1, dim, rows, heap, ids, seqs, meta);
    segment = Segment.open(file, 1);
    Path int8File = dir.resolve("seg_2.seg");
    SegmentWriter.write(int8File, 2, dim, rows, heap, ids, seqs, meta, true);
    int8Segment = Segment.open(int8File, 2);
    prepared = int8Segment.prepareInt8(query);
  }

  @TearDown(Level.Trial)
  public void tearDown() throws IOException {
    segment.close();
    int8Segment.close();
    try (var files = Files.list(dir)) {
      for (Path p : files.toList()) {
        Files.delete(p);
      }
    }
    Files.delete(dir);
  }

  /** Dot product of the query with every row of a heap array. */
  @Benchmark
  public float[] heapArray() {
    for (int i = 0; i < rows; i++) {
      int base = i * dim;
      float d = 0f;
      for (int j = 0; j < dim; j++) {
        d += query[j] * heap[base + j];
      }
      out[i] = d;
    }
    return out;
  }

  /** The same dot products from the int8 codes of a mapped segment (ADR-0005). */
  @Benchmark
  public float[] mappedInt8() {
    int8Segment.scoreRowsInt8(prepared, 0f, false, 0, rows, out);
    return out;
  }

  /** The same dot products, read from the memory-mapped segment. */
  @Benchmark
  public float[] mappedSegment() {
    segment.scoreRows(query, 0f, false, 0, rows, out);
    return out;
  }
}

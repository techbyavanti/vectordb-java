package dev.vectordb.bench;

import dev.vectordb.storage.Int8Quantizer;
import dev.vectordb.storage.Int8Query;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import dev.vectordb.storage.SegmentWriter;
import dev.vectordb.vectorization.VectorKernels;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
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
 * Cost of scoring all rows of a memory-mapped segment, float32 and int8, with each kernel set
 * (ADR-0010), and the v0.3.0 loops (float32, and int8 with float weights times bytes) over off-heap
 * copies of the same data. All methods compute dot products for one query.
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
    jvmArgsAppend = {
      "-Xmx4g",
      "--enable-native-access=ALL-UNNAMED",
      "--add-modules",
      "jdk.incubator.vector"
    })
@State(Scope.Benchmark)
public class SegmentScanBench {

  private static final ValueLayout.OfFloat FLOAT =
      ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

  /** The kernel set of the mapped segments. */
  public enum Kernels {
    SCALAR {
      @Override
      VectorKernels get() {
        return VectorKernels.scalar();
      }
    },
    VECTORIZED {
      @Override
      VectorKernels get() {
        return VectorKernels.vectorized()
            .orElseThrow(() -> new IllegalStateException("start with jdk.incubator.vector"));
      }
    };

    abstract VectorKernels get();
  }

  @Param({"100000"})
  public int rows;

  @Param({"128", "768"})
  public int dim;

  @Param({"SCALAR", "VECTORIZED"})
  public Kernels kernels = Kernels.SCALAR;

  private float[] query = new float[0];
  private float[] out = new float[0];
  private Path dir = Path.of(".");
  private Segment segment;
  private Segment int8Segment;
  private Int8Query prepared;
  private MemorySegment v030Codes = MemorySegment.NULL;
  private MemorySegment v030Floats = MemorySegment.NULL;
  private float[] v030Weights = new float[0];

  @Setup(Level.Trial)
  public void setup() throws IOException {
    Random rnd = new Random(7);
    float[] heap = new float[rows * dim];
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
    segment = Segment.open(file, 1, kernels.get());
    Path int8File = dir.resolve("seg_2.seg");
    SegmentWriter.write(int8File, 2, dim, rows, heap, ids, seqs, meta, true);
    int8Segment = Segment.open(int8File, 2, kernels.get());
    prepared = int8Segment.prepareInt8(query);
    Int8Quantizer.Params p = Int8Quantizer.train(heap, rows, dim);
    v030Floats = Arena.ofAuto().allocate(4L * rows * dim, 64);
    MemorySegment.copy(heap, 0, v030Floats, FLOAT, 0, heap.length);
    v030Codes = Arena.ofAuto().allocate((long) rows * dim, 64);
    for (int r = 0; r < rows; r++) {
      for (int j = 0; j < dim; j++) {
        v030Codes.set(
            ValueLayout.JAVA_BYTE,
            (long) r * dim + j,
            (byte) Int8Quantizer.encode(heap[r * dim + j], p, j));
      }
    }
    v030Weights = new float[dim];
    for (int j = 0; j < dim; j++) {
      v030Weights[j] = query[j] * p.step()[j];
    }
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

  /** Float32 rows of the mapped segment. */
  @Benchmark
  public float[] float32() {
    segment.scoreRows(query, 0f, false, 0, rows, out);
    return out;
  }

  /** Int8 codes of the mapped segment, with the 8-bit query and integer products. */
  @Benchmark
  public float[] int8() {
    int8Segment.scoreRowsInt8(prepared, 0f, false, 0, rows, out);
    return out;
  }

  /** The v0.3.0 float32 loop, inlined in the segment; it does not use the kernel set. */
  @Benchmark
  public float[] float32V030() {
    for (int i = 0; i < rows; i++) {
      long off = 4L * i * dim;
      float d = 0f;
      for (int j = 0; j < dim; j++) {
        d += query[j] * v030Floats.get(FLOAT, off + 4L * j);
      }
      out[i] = d;
    }
    return out;
  }

  /** The v0.3.0 int8 loop: float weights times each byte; it does not use the kernel set. */
  @Benchmark
  public float[] int8V030() {
    for (int i = 0; i < rows; i++) {
      long off = (long) i * dim;
      float d = 0f;
      for (int j = 0; j < dim; j++) {
        d += v030Weights[j] * (v030Codes.get(ValueLayout.JAVA_BYTE, off + j) & 0xFF);
      }
      out[i] = d;
    }
    return out;
  }
}

package dev.vectordb.bench;

import dev.vectordb.Hit;
import dev.vectordb.VectorCollection;
import dev.vectordb.eval.AnnDataset;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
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
import org.openjdk.jmh.annotations.Warmup;

/**
 * Exact top-k search latency. Sample mode gives the p50 / p95 / p99 distribution.
 *
 * <pre>
 * java -jar vectordb-bench/target/benchmarks.jar ExactSearchBench \
 *     -p dataset=sift-128-euclidean -p limit=100000 -jvmArgs "-Xmx4g -Dvectordb.data=data"
 * </pre>
 *
 * <p>JMH state with {@code Scope.Benchmark}: set up once, then only read by the benchmark threads.
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 5)
@Measurement(iterations = 5, time = 5)
@Fork(
    value = 1,
    jvmArgsAppend = {"-Xmx4g", "--add-modules", "jdk.incubator.vector"})
@State(Scope.Benchmark)
public class ExactSearchBench {

  /** {@link BenchData#SYNTHETIC} or a directory name under the data directory. */
  @Param({BenchData.SYNTHETIC})
  public String dataset = BenchData.SYNTHETIC;

  /** Rows to index. 0 means all rows. */
  @Param({"50000"})
  public int limit;

  @Param({"10"})
  public int k;

  private VectorCollection collection;
  private float[][] queries;
  private int next;

  @Setup(Level.Trial)
  public void setup() throws IOException {
    Path data = Path.of(System.getProperty("vectordb.data", "data"));
    AnnDataset ds = BenchData.load(data, dataset, limit == 0 ? Integer.MAX_VALUE : limit, 1_000);
    collection = BenchData.build(ds);
    queries = new float[ds.queries().rows()][];
    for (int i = 0; i < queries.length; i++) {
      queries[i] = ds.queries().row(i);
    }
  }

  @Benchmark
  public List<Hit> search() {
    float[] q = queries[next];
    next = (next + 1) % queries.length;
    return collection.search(q, k, null);
  }
}

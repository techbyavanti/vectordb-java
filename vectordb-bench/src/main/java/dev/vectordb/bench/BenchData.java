package dev.vectordb.bench;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Metric;
import dev.vectordb.VectorCollection;
import dev.vectordb.VectorRecord;
import dev.vectordb.eval.AnnDataset;
import dev.vectordb.eval.FloatMatrix;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.IntFunction;

/**
 * Loads benchmark datasets and builds collections from them.
 *
 * <p>Stateless and thread-safe.
 */
public final class BenchData {

  /** Name of the built-in synthetic dataset: Gaussian vectors, the original baseline workload. */
  public static final String SYNTHETIC = "synthetic-gaussian";

  private BenchData() {}

  /**
   * Loads {@code name} from {@code dataDir/name}, or generates the synthetic dataset.
   *
   * @param baseLimit rows to index ({@code Integer.MAX_VALUE} for all)
   * @param queryLimit queries to load
   */
  public static AnnDataset load(Path dataDir, String name, int baseLimit, int queryLimit)
      throws IOException {
    if (name.equals(SYNTHETIC)) {
      int n = baseLimit == Integer.MAX_VALUE ? 50_000 : baseLimit;
      int q = queryLimit == Integer.MAX_VALUE ? 200 : queryLimit;
      return synthetic(n, q, 128, 0L);
    }
    return AnnDataset.load(dataDir.resolve(name), baseLimit, queryLimit);
  }

  /** Gaussian vectors, cosine metric, no ground truth. Same generator as the first baseline. */
  public static AnnDataset synthetic(int n, int queries, int dim, long seed) {
    Random rng = new Random(seed);
    float[] base = new float[n * dim];
    for (int i = 0; i < base.length; i++) {
      base[i] = (float) rng.nextGaussian();
    }
    float[] q = new float[queries * dim];
    for (int i = 0; i < q.length; i++) {
      q[i] = (float) rng.nextGaussian();
    }
    return new AnnDataset(
        SYNTHETIC, "cosine", new FloatMatrix(base, n, dim), new FloatMatrix(q, queries, dim), null);
  }

  /** Builds an exact collection. Record IDs are row numbers as strings. */
  public static VectorCollection build(AnnDataset ds) {
    FloatMatrix m = ds.base();
    VectorCollection col = new VectorCollection(m.dim(), Metric.parse(ds.metric()));
    List<VectorRecord> batch = new ArrayList<>(10_000);
    for (int i = 0; i < m.rows(); i++) {
      batch.add(new VectorRecord(Integer.toString(i), m.row(i)));
      if (batch.size() == 10_000) {
        col.upsert(batch);
        batch.clear();
      }
    }
    col.upsert(batch);
    return col;
  }

  /**
   * Exact distance (lower is better) in double precision between base row {@code row} and {@code
   * query}: squared L2, or negative dot / cosine similarity.
   */
  public static double distance(AnnDataset ds, int row, float[] query) {
    FloatMatrix b = ds.base();
    int dim = b.dim();
    double dot = 0;
    double l2 = 0;
    double bn = 0;
    double qn = 0;
    for (int j = 0; j < dim; j++) {
      double x = b.data()[row * dim + j];
      double y = query[j];
      dot += x * y;
      l2 += (x - y) * (x - y);
      bn += x * x;
      qn += y * y;
    }
    return switch (Metric.parse(ds.metric())) {
      case L2 -> l2;
      case DOT -> -dot;
      case COSINE -> (bn == 0 || qn == 0) ? 0 : -dot / Math.sqrt(bn * qn);
    };
  }

  /**
   * Writes every base row of {@code ds} to a new {@link DurableCollection} in {@code dir}, in
   * batches of 1,000, flushes, and closes it. Record IDs are row numbers as strings.
   *
   * @return seconds from open to the end of close
   */
  public static double writeDurable(AnnDataset ds, Path dir, CollectionOptions options)
      throws IOException {
    return writeDurable(ds, dir, options, row -> Map.of());
  }

  /** As {@link #writeDurable(AnnDataset, Path, CollectionOptions)}, with metadata. */
  public static double writeDurable(
      AnnDataset ds, Path dir, CollectionOptions options, IntFunction<Map<String, Object>> metadata)
      throws IOException {
    FloatMatrix m = ds.base();
    long t0 = System.nanoTime();
    try (DurableCollection c =
        DurableCollection.open(dir, m.dim(), Metric.parse(ds.metric()), options)) {
      List<VectorRecord> batch = new ArrayList<>(1000);
      for (int i = 0; i < m.rows(); i++) {
        batch.add(new VectorRecord(Integer.toString(i), m.row(i), metadata.apply(i)));
        if (batch.size() == 1000) {
          c.upsert(batch);
          batch.clear();
        }
      }
      c.upsert(batch);
      c.flush();
      c.compact(); // waits for background merges, so every report measures a complete layout
    }
    return (System.nanoTime() - t0) / 1e9;
  }

  /**
   * Independent exact ground truth in double precision, for datasets without a ground-truth file.
   * Returns the top {@code k} row numbers per query, best first.
   */
  public static int[][] bruteForce(AnnDataset ds, int k) {
    FloatMatrix b = ds.base();
    FloatMatrix q = ds.queries();
    int dim = b.dim();
    Metric metric = Metric.parse(ds.metric());
    double[] baseNorm = new double[b.rows()];
    for (int i = 0; i < b.rows(); i++) {
      double s = 0;
      for (int j = 0; j < dim; j++) {
        double x = b.data()[i * dim + j];
        s += x * x;
      }
      baseNorm[i] = Math.sqrt(s);
    }
    int[][] out = new int[q.rows()][];
    Integer[] order = new Integer[b.rows()];
    double[] score = new double[b.rows()];
    for (int qi = 0; qi < q.rows(); qi++) {
      double qn = 0;
      for (int j = 0; j < dim; j++) {
        double x = q.data()[qi * dim + j];
        qn += x * x;
      }
      qn = Math.sqrt(qn);
      for (int i = 0; i < b.rows(); i++) {
        double dot = 0;
        double l2 = 0;
        for (int j = 0; j < dim; j++) {
          double x = b.data()[i * dim + j];
          double y = q.data()[qi * dim + j];
          dot += x * y;
          l2 += (x - y) * (x - y);
        }
        score[i] =
            switch (metric) {
              case DOT -> dot;
              case L2 -> -l2;
              case COSINE -> (baseNorm[i] == 0 || qn == 0) ? 0 : dot / (baseNorm[i] * qn);
            };
        order[i] = i;
      }
      Arrays.sort(order, (x, y) -> Double.compare(score[y], score[x]));
      out[qi] = new int[Math.min(k, order.length)];
      for (int i = 0; i < out[qi].length; i++) {
        out[qi][i] = order[i];
      }
    }
    return out;
  }
}

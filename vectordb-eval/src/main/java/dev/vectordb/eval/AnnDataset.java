package dev.vectordb.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * A nearest-neighbor benchmark dataset in the layout written by {@code
 * scripts/datasets/hdf5_to_vecs.py}:
 *
 * <pre>
 * data/&lt;name&gt;/base.fvecs         vectors to index
 * data/&lt;name&gt;/query.fvecs        query vectors
 * data/&lt;name&gt;/groundtruth.ivecs  true neighbor row numbers per query, best first
 * data/&lt;name&gt;/meta.json          {"name": ..., "metric": "l2" | "cosine" | "dot", ...}
 * </pre>
 *
 * @param metric metric name as used by {@code dev.vectordb.Metric.parse}
 * @param groundTruth null when {@code base} was truncated, because the file's neighbors then refer
 *     to rows that may not be loaded
 *     <p>Equality is by identity of the arrays; instances are not used as map keys.
 *     <p>Thread-safe when no thread changes the matrices or the ground-truth arrays, which are not
 *     copied.
 */
@SuppressWarnings("ArrayRecordComponent")
public record AnnDataset(
    String name,
    String metric,
    FloatMatrix base,
    FloatMatrix queries,
    int @Nullable [][] groundTruth) {

  /** Loads the dataset. {@code baseLimit} and {@code queryLimit} cap the rows read. */
  public static AnnDataset load(Path dir, int baseLimit, int queryLimit) throws IOException {
    JsonNode meta = new ObjectMapper().readTree(dir.resolve("meta.json").toFile());
    String name = meta.path("name").asText(dir.getFileName().toString());
    String metric = meta.path("metric").asText();
    if (metric.isEmpty()) {
      throw new IOException(dir + "/meta.json: missing \"metric\"");
    }
    FloatMatrix base = VecsIO.readFvecs(dir.resolve("base.fvecs"), baseLimit);
    FloatMatrix queries = VecsIO.readFvecs(dir.resolve("query.fvecs"), queryLimit);
    long fullRows = meta.path("base_rows").asLong(-1);
    boolean truncated = fullRows < 0 ? baseLimit != Integer.MAX_VALUE : base.rows() < fullRows;
    int @Nullable [][] gt = null;
    Path gtFile = dir.resolve("groundtruth.ivecs");
    if (!truncated && Files.exists(gtFile)) {
      gt = VecsIO.readIvecs(gtFile, queries.rows());
    }
    return new AnnDataset(name, metric, base, queries, gt);
  }
}

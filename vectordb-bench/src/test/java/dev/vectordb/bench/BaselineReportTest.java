package dev.vectordb.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vectordb.eval.AnnDataset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BaselineReportTest {

  @Test
  void exactSearchHasFullRecallAgainstBruteForce() {
    AnnDataset ds = BenchData.synthetic(2_000, 20, 16, 7L);
    Map<String, Object> row = BaselineReport.run(ds, 10, 5);
    assertEquals(1.0, (double) Objects.requireNonNull(row.get("recall@10")), 1e-9);
    assertEquals("brute force", row.get("ground truth"));
  }

  @Test
  void percentileIsNearestRank() {
    double[] s = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
    assertEquals(5, BaselineReport.pct(s, 0.50));
    assertEquals(10, BaselineReport.pct(s, 0.95));
    assertEquals(1, BaselineReport.pct(s, 0.0));
  }

  @Test
  void writesJsonAndMarkdown(@TempDir Path tmp) throws Exception {
    BaselineReport.main(
        new String[] {
          "--datasets",
          BenchData.SYNTHETIC,
          "--limit",
          "500",
          "--queries",
          "5",
          "--warmup",
          "1",
          "--out",
          tmp.toString(),
          "--name",
          "t"
        });
    assertTrue(Files.readString(tmp.resolve("t.md")).contains("synthetic-gaussian"));
    assertTrue(Files.readString(tmp.resolve("t.json")).contains("\"recall@10\""));
  }
}

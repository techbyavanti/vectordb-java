package dev.vectordb.eval;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IoTest {

  @TempDir Path tmp;

  @Test
  void fvecsRoundTripAndLimit() throws IOException {
    FloatMatrix m = new FloatMatrix(new float[] {1, 2, 3, 4, 5, 6}, 3, 2);
    Path f = tmp.resolve("x.fvecs");
    VecsIO.writeFvecs(f, m);
    assertEquals(3 * (4 + 8), Files.size(f));
    FloatMatrix back = VecsIO.readFvecs(f);
    assertArrayEquals(m.data(), back.data());
    assertEquals(2, back.dim());
    FloatMatrix two = VecsIO.readFvecs(f, 2);
    assertEquals(2, two.rows());
    assertArrayEquals(new float[] {3, 4}, two.row(1));
  }

  @Test
  void ivecsRoundTrip() throws IOException {
    int[][] rows = {{1, 2, 3}, {4, 5, 6}};
    Path f = tmp.resolve("x.ivecs");
    VecsIO.writeIvecs(f, rows);
    assertArrayEquals(rows, VecsIO.readIvecs(f));
  }

  @Test
  void raggedFvecsRejected() throws IOException {
    Path a = tmp.resolve("a.fvecs");
    VecsIO.writeFvecs(a, new FloatMatrix(new float[] {1, 2}, 1, 2));
    byte[] first = Files.readAllBytes(a);
    Path b = tmp.resolve("b.fvecs");
    VecsIO.writeFvecs(b, new FloatMatrix(new float[] {1, 2, 3}, 1, 3));
    Files.write(a, Files.readAllBytes(b), java.nio.file.StandardOpenOption.APPEND);
    assertTrue(first.length > 0);
    assertThrows(IOException.class, () -> VecsIO.readFvecs(a));
  }

  @Test
  void qrelsReadsBeirAndTrecFormats() throws IOException {
    Path beir = tmp.resolve("test.tsv");
    Files.writeString(beir, "query-id\tcorpus-id\tscore\nq1\td1\t1\nq1\td2\t2\n");
    assertEquals(Map.of("d1", 1, "d2", 2), Qrels.read(beir).forQuery("q1"));

    Path trec = tmp.resolve("qrels.txt");
    Files.writeString(trec, "q1 0 d1 1\nq2 0 d9 0\n");
    Qrels q = Qrels.read(trec);
    assertEquals(1, q.forQuery("q1").get("d1"));
    assertEquals(0, q.forQuery("q2").get("d9"));
  }

  @Test
  void runWriteReadKeepsOrder() throws IOException {
    Run run = Run.fromRankedIds(Map.of("q1", List.of("b", "a", "c")));
    Path f = tmp.resolve("run.txt");
    run.write(f, "test");
    assertEquals(
        List.of("b", "a", "c"), Run.read(f).ranked("q1").stream().map(Run.Entry::docId).toList());
  }

  @Test
  void annDatasetDropsGroundTruthWhenTruncated() throws IOException {
    Path dir = tmp.resolve("ds");
    Files.createDirectories(dir);
    VecsIO.writeFvecs(
        dir.resolve("base.fvecs"), new FloatMatrix(new float[] {0, 0, 1, 1, 2, 2}, 3, 2));
    VecsIO.writeFvecs(dir.resolve("query.fvecs"), new FloatMatrix(new float[] {0, 0}, 1, 2));
    VecsIO.writeIvecs(dir.resolve("groundtruth.ivecs"), new int[][] {{0, 1, 2}});
    Files.writeString(
        dir.resolve("meta.json"), "{\"name\":\"tiny\",\"metric\":\"l2\",\"base_rows\":3}");

    AnnDataset full = AnnDataset.load(dir, Integer.MAX_VALUE, Integer.MAX_VALUE);
    assertNotNull(full.groundTruth());
    assertEquals("l2", full.metric());
    assertNull(AnnDataset.load(dir, 2, Integer.MAX_VALUE).groundTruth());
  }

  @Test
  void beirDatasetLoadsJudgedQueriesOnly() throws IOException {
    Path dir = tmp.resolve("tiny");
    Files.createDirectories(dir.resolve("qrels"));
    Files.writeString(
        dir.resolve("corpus.jsonl"),
        "{\"_id\":\"d1\",\"title\":\"T\",\"text\":\"body\"}\n{\"_id\":\"d2\",\"title\":\"\",\"text\":\"x\"}\n");
    Files.writeString(
        dir.resolve("queries.jsonl"),
        "{\"_id\":\"q1\",\"text\":\"find\"}\n{\"_id\":\"q2\",\"text\":\"unjudged\"}\n");
    Files.writeString(dir.resolve("qrels/test.tsv"), "query-id\tcorpus-id\tscore\nq1\td1\t1\n");
    BeirDataset ds = BeirDataset.load(dir, "test");
    assertEquals(2, ds.corpus().size());
    assertEquals("T body", Objects.requireNonNull(ds.corpus().get("d1")).fullText());
    assertEquals("x", Objects.requireNonNull(ds.corpus().get("d2")).fullText());
    assertEquals(Map.of("q1", "find"), ds.queries());
  }
}

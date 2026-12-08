package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RrfTest {

  private static List<Hit> list(String... ids) {
    return java.util.Arrays.stream(ids).map(id -> new Hit(id, 0f, Map.of("from", id))).toList();
  }

  /** Hand-computed with k = 60: a = 1/61 + 1/63, b = 1/62 + 1/61, c = 1/63, d = 1/62. */
  @Test
  void fusedScoresMatchTheFormula() {
    List<Hit> fused = Rrf.fuse(List.of(list("a", "b", "c"), list("b", "d", "a")), 60, 10);
    assertEquals(List.of("b", "a", "d", "c"), fused.stream().map(Hit::id).toList());
    assertEquals(1.0 / 62 + 1.0 / 61, fused.get(0).score(), 1e-6);
    assertEquals(1.0 / 61 + 1.0 / 63, fused.get(1).score(), 1e-6);
    assertEquals(1.0 / 62, fused.get(2).score(), 1e-6);
    assertEquals(Map.of("from", "b"), fused.get(0).metadata());
  }

  @Test
  void tiesBreakByBestRankThenId() {
    // x and y have equal scores (1/61 + 1/62 each); x ranks first somewhere, so x wins.
    List<Hit> fused = Rrf.fuse(List.of(list("x", "y"), list("y", "x")), 60, 10);
    assertEquals(List.of("x", "y"), fused.stream().map(Hit::id).toList());
    List<Hit> same = Rrf.fuse(List.of(list("q"), list("p")), 60, 10);
    assertEquals(List.of("p", "q"), same.stream().map(Hit::id).toList(), "then by ID");
  }

  /** Hand-computed with k = 60 and weights 2 and 0.5: a = 2/61 + 0.5/62, b = 2/62 + 0.5/61. */
  @Test
  void weightsScaleEachList() {
    List<Hit> fused =
        Rrf.fuse(List.of(list("a", "b"), list("b", "a")), new double[] {2, 0.5}, 60, 10);
    assertEquals(List.of("a", "b"), fused.stream().map(Hit::id).toList());
    assertEquals(2.0 / 61 + 0.5 / 62, fused.get(0).score(), 1e-6);
    assertEquals(2.0 / 62 + 0.5 / 61, fused.get(1).score(), 1e-6);
    List<Hit> only = Rrf.fuse(List.of(list("a"), list("z")), new double[] {1, 0}, 60, 10);
    assertEquals(List.of("a"), only.stream().map(Hit::id).toList(), "weight 0 leaves a list out");
    assertThrows(
        IllegalArgumentException.class,
        () -> Rrf.fuse(List.of(list("a")), new double[] {1, 1}, 60, 10));
    assertThrows(
        IllegalArgumentException.class,
        () -> Rrf.fuse(List.of(list("a")), new double[] {Double.NaN}, 60, 10));
  }

  @Test
  void limitAndEmptyLists() {
    assertEquals(1, Rrf.fuse(List.of(list("a", "b"), list()), 60, 1).size());
    assertEquals(0, Rrf.fuse(List.of(list(), list()), 60, 5).size());
    assertThrows(IllegalArgumentException.class, () -> Rrf.fuse(List.of(), 0, 5));
  }
}

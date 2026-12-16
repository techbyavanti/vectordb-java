package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The metadata index answers {@link Filters} the same way as the predicates (ADR-0004 decision 7).
 * The oracle is a test of the predicate on each row.
 */
class MetadataIndexTest {

  private static final int ROWS = 2_000;
  private static final Set<String> INDEXED = Set.of("tag", "flag", "num", "mixed");
  private static final long BIG = 1L << 53;

  /** Values of every type that metadata holds, with edge cases. */
  private static Object randomValue(Random rnd) {
    return switch (rnd.nextInt(12)) {
      case 0 -> "t" + rnd.nextInt(5);
      case 1 -> rnd.nextBoolean();
      case 2 -> rnd.nextInt(20) - 10;
      case 3 -> (long) rnd.nextInt(20) - 10;
      case 4 -> BIG + rnd.nextInt(3); // longs that are equal as doubles
      case 5 -> (double) (rnd.nextInt(20) - 10) / 2;
      case 6 -> (float) rnd.nextInt(10) / 4;
      case 7 -> rnd.nextBoolean() ? -0.0 : 0.0;
      case 8 -> Double.NaN;
      case 9 -> List.of("t" + rnd.nextInt(3));
      case 10 -> Map.of("inner", 1);
      default -> Double.POSITIVE_INFINITY;
    };
  }

  private static List<Map<String, Object>> randomRows(Random rnd) {
    List<Map<String, Object>> rows = new ArrayList<>();
    for (int r = 0; r < ROWS; r++) {
      Map<String, Object> m = new HashMap<>();
      if (rnd.nextInt(10) > 0) {
        m.put("tag", "t" + rnd.nextInt(5));
      }
      if (rnd.nextInt(10) > 0) {
        m.put("flag", rnd.nextBoolean());
      }
      if (rnd.nextInt(10) > 0) {
        m.put("num", rnd.nextInt(100));
      }
      m.put("mixed", randomValue(rnd));
      m.put("plain", rnd.nextInt(4)); // not indexed
      rows.add(m);
    }
    return rows;
  }

  private static Predicate<Map<String, Object>> randomLeaf(Random rnd) {
    String field = List.of("tag", "flag", "num", "mixed", "plain").get(rnd.nextInt(5));
    double bound = rnd.nextInt(24) - 12 + (rnd.nextBoolean() ? 0 : 0.5);
    return switch (rnd.nextInt(7)) {
      case 0 -> Filters.equal(field, randomValue(rnd));
      case 1 -> Filters.in(field, List.of(randomValue(rnd), randomValue(rnd)));
      case 2 -> Filters.greaterThan(field, bound);
      case 3 -> Filters.atLeast(field, rnd.nextInt(10) == 0 ? Double.NaN : bound);
      case 4 -> Filters.lessThan(field, bound);
      case 5 -> Filters.atMost(field, BIG);
      default -> Filters.equal(field, rnd.nextInt(100));
    };
  }

  private static Predicate<Map<String, Object>> randomFilter(Random rnd, int depth) {
    if (depth == 0 || rnd.nextInt(3) == 0) {
      return randomLeaf(rnd);
    }
    List<Predicate<Map<String, Object>>> clauses = new ArrayList<>();
    int n = 1 + rnd.nextInt(3);
    for (int i = 0; i < n; i++) {
      clauses.add(randomFilter(rnd, depth - 1));
    }
    return rnd.nextBoolean() ? Filters.and(clauses) : Filters.or(clauses);
  }

  private static BitSet expected(List<Map<String, Object>> rows, Predicate<Map<String, Object>> f) {
    BitSet bits = new BitSet(rows.size());
    for (int r = 0; r < rows.size(); r++) {
      if (f.test(rows.get(r))) {
        bits.set(r);
      }
    }
    return bits;
  }

  private static @Nullable RowMatch answer(
      MetadataIndex index, Predicate<Map<String, Object>> filter) {
    return ((IndexableFilter) filter).rows(index);
  }

  @Test
  void indexAnswersMatchThePredicateOnEveryRow() throws IOException {
    Random rnd = new Random(71);
    List<Map<String, Object>> rows = randomRows(rnd);
    MetadataIndex index = MetadataIndex.build(rows.size(), rows::get, INDEXED);
    int answered = 0;
    int exact = 0;
    for (int i = 0; i < 3_000; i++) {
      Predicate<Map<String, Object>> filter = randomFilter(rnd, 3);
      BitSet want = expected(rows, filter);
      RowMatch got = answer(index, filter);
      if (got == null) {
        continue;
      }
      answered++;
      BitSet missing = (BitSet) want.clone();
      missing.andNot(got.rows());
      assertTrue(missing.isEmpty(), "every matching row is in the answer: " + filter);
      if (got.exact()) {
        exact++;
        assertEquals(want, got.rows(), "an exact answer holds only matching rows: " + filter);
      }
    }
    assertTrue(answered > 1_000, "the index answers most filters: " + answered);
    assertTrue(exact > 500, "many answers are exact: " + exact);
  }

  @Test
  void largeIntegerEqualityIsNotExact() throws IOException {
    List<Map<String, Object>> rows = List.of(Map.of("num", BIG), Map.of("num", BIG + 1));
    MetadataIndex index = MetadataIndex.build(rows.size(), rows::get, Set.of("num"));
    RowMatch m = answer(index, Filters.equal("num", BIG + 1));
    assertNotNull(m);
    assertEquals(2, m.rows().cardinality(), "both are candidates");
    assertTrue(!m.exact(), "the filter checks them again");
  }

  @Test
  void fieldWithoutIndexAndListValuesHaveNoAnswer() throws IOException {
    List<Map<String, Object>> rows = List.of(Map.of("tag", "a", "plain", 1));
    MetadataIndex index = MetadataIndex.build(rows.size(), rows::get, Set.of("tag"));
    assertNull(answer(index, Filters.equal("plain", 1)));
    assertNull(answer(index, Filters.equal("tag", List.of("a"))));
    assertNull(answer(index, Filters.or(List.of(Filters.equal("tag", "a"), m -> true))));
    RowMatch partial = answer(index, Filters.and(List.of(Filters.equal("tag", "a"), m -> true)));
    assertNotNull(partial);
    assertTrue(!partial.exact(), "an and with an unindexed clause is checked again");
  }
}

package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FiltersTest {

  private static final Map<String, Object> META =
      Map.of("year", 2020, "price", 10.0, "id", 9_007_199_254_740_993L, "tag", "a");

  @Test
  void numbersEqualByValueAcrossTypes() {
    assertTrue(Filters.equal("price", 10).test(META), "integer 10 equals double 10.0");
    assertTrue(Filters.equal("year", 2020L).test(META), "Integer equals Long");
    assertTrue(Filters.equal("year", 2020.0).test(META));
    assertFalse(Filters.equal("year", 2021).test(META));
    assertFalse(Filters.equal("year", "2020").test(META), "a string is not a number");
  }

  @Test
  void largeIntegersCompareExactly() {
    // 2^53 + 1 and 2^53 are equal as doubles; as integers they differ.
    assertFalse(Filters.equal("id", 9_007_199_254_740_992L).test(META));
    assertTrue(Filters.equal("id", 9_007_199_254_740_993L).test(META));
  }

  @Test
  void inUsesTheSameEquality() {
    assertTrue(Filters.in("price", List.of(5, 10)).test(META));
    assertTrue(Filters.in("tag", List.of("b", "a")).test(META));
    assertFalse(Filters.in("tag", List.of("b")).test(META));
    assertFalse(Filters.in("missing", List.of("a")).test(META));
  }

  @Test
  void boundsIncludeOrExcludeTheBound() {
    assertTrue(Filters.atLeast("year", 2020).test(META));
    assertFalse(Filters.greaterThan("year", 2020).test(META));
    assertTrue(Filters.atMost("price", 10).test(META));
    assertFalse(Filters.lessThan("price", 10).test(META));
    assertFalse(Filters.atLeast("tag", 0).test(META), "not a number");
  }
}

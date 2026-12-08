package dev.vectordb.server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class FilterTranslatorTest {

  private final FilterTranslator translator = new FilterTranslator();
  private final Map<String, Object> meta = Map.of("year", 2020, "tag", "x", "score", 0.5);

  private boolean matches(Map<String, Object> filter) {
    Predicate<Map<String, Object>> p = translator.translate(filter);
    return p.test(meta);
  }

  @Test
  void fieldOperators() {
    assertTrue(matches(Map.of("tag", "x")), "a plain value is $eq");
    assertTrue(matches(Map.of("tag", Map.of("$in", List.of("y", "x")))));
    assertTrue(matches(Map.of("year", Map.of("$gte", 2020, "$lt", 2021))), "operators combine");
    assertFalse(matches(Map.of("year", Map.of("$gt", 2020))));
    assertTrue(matches(Map.of("score", Map.of("$lte", 0.5))));
  }

  @Test
  void logicalOperators() {
    assertTrue(matches(Map.of("$or", List.of(Map.of("tag", "y"), Map.of("year", 2020)))));
    assertFalse(matches(Map.of("$and", List.of(Map.of("tag", "x"), Map.of("year", 1999)))));
    assertFalse(matches(Map.of("tag", "x", "year", 1999)), "several keys must all match");
  }

  @Test
  void invalidFiltersAreRejected() {
    for (Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of(),
            Map.of("tag", Map.of("$regex", "x")),
            Map.of("$not", List.of(Map.of("tag", "x"))),
            Map.of("$and", List.of()),
            Map.of("$and", List.of("tag")),
            Map.of("year", Map.of("$gt", "2020")),
            Map.of("tag", Map.of("$in", List.of())),
            Map.of("tag", Map.of()))) {
      ServiceException e = assertThrows(ServiceException.class, () -> translator.translate(bad));
      assertEquals(ErrorCode.INVALID_FILTER, e.errorCode(), bad.toString());
    }
  }

  @Test
  void deepNestingIsRejected() {
    Map<String, Object> f = Map.of("tag", "x");
    for (int i = 0; i <= FilterTranslator.MAX_DEPTH; i++) {
      f = Map.of("$and", List.of(f));
    }
    Map<String, Object> deep = f;
    assertThrows(ServiceException.class, () -> translator.translate(deep));
  }
}

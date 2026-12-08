package dev.vectordb.server.service;

import dev.vectordb.Filters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Translates a JSON filter (ADR-0009) to a core predicate. Syntax, as in Chroma:
 *
 * <ul>
 *   <li>{@code {"field": {"$eq": v}}}, {@code $in} (list), {@code $gt}, {@code $gte}, {@code $lt},
 *       {@code $lte} (numbers); {@code {"field": v}} is short for {@code $eq}.
 *   <li>{@code {"$and": [...]}} and {@code {"$or": [...]}}.
 *   <li>Several keys in one object, or several operators for one field, must all match.
 * </ul>
 *
 * <p>Field operators and logical operators are tables, so a new operator is one entry. Stateless
 * and thread-safe.
 */
@Component
public class FilterTranslator {

  /** The deepest nesting of {@code $and} and {@code $or}. */
  static final int MAX_DEPTH = 8;

  private static final Map<String, BiFunction<String, Object, Predicate<Map<String, Object>>>>
      FIELD_OPERATORS =
          Map.of(
              "$eq", Filters::equal,
              "$in", (field, v) -> Filters.in(field, list(field, "$in", v)),
              "$gt", (field, v) -> Filters.greaterThan(field, number(field, "$gt", v)),
              "$gte", (field, v) -> Filters.atLeast(field, number(field, "$gte", v)),
              "$lt", (field, v) -> Filters.lessThan(field, number(field, "$lt", v)),
              "$lte", (field, v) -> Filters.atMost(field, number(field, "$lte", v)));

  private static final Map<
          String, Function<List<Predicate<Map<String, Object>>>, Predicate<Map<String, Object>>>>
      LOGICAL_OPERATORS = Map.of("$and", Filters::and, "$or", Filters::or);

  /**
   * The predicate of {@code filter}.
   *
   * @throws ServiceException {@link ErrorCode#INVALID_FILTER} when the filter is not valid
   */
  public Predicate<Map<String, Object>> translate(Map<String, Object> filter) {
    return object(filter, 0);
  }

  private Predicate<Map<String, Object>> object(Map<?, ?> filter, int depth) {
    if (depth > MAX_DEPTH) {
      throw invalid("filter is nested deeper than " + MAX_DEPTH + " levels");
    }
    if (filter.isEmpty()) {
      throw invalid("a filter object must not be empty");
    }
    List<Predicate<Map<String, Object>>> clauses = new ArrayList<>();
    for (Map.Entry<?, ?> e : filter.entrySet()) {
      String key = String.valueOf(e.getKey());
      Object value = e.getValue();
      if (key.startsWith("$")) {
        clauses.add(logical(key, value, depth));
      } else if (value instanceof Map<?, ?> ops) {
        clauses.add(field(key, ops));
      } else {
        clauses.add(Filters.equal(key, requireValue(key, value)));
      }
    }
    return clauses.size() == 1 ? clauses.getFirst() : Filters.and(clauses);
  }

  private Predicate<Map<String, Object>> logical(String operator, Object value, int depth) {
    var combine = LOGICAL_OPERATORS.get(operator);
    if (combine == null) {
      throw invalid(
          "unknown operator " + operator + "; expected one of " + LOGICAL_OPERATORS.keySet());
    }
    if (!(value instanceof List<?> items) || items.isEmpty()) {
      throw invalid(operator + " needs a non-empty list of filter objects");
    }
    List<Predicate<Map<String, Object>>> clauses = new ArrayList<>();
    for (Object item : items) {
      if (!(item instanceof Map<?, ?> child)) {
        throw invalid(operator + " needs a list of filter objects");
      }
      clauses.add(object(child, depth + 1));
    }
    return combine.apply(clauses);
  }

  private static Predicate<Map<String, Object>> field(String field, Map<?, ?> operators) {
    if (operators.isEmpty()) {
      throw invalid("field '" + field + "' has no operator");
    }
    List<Predicate<Map<String, Object>>> clauses = new ArrayList<>();
    for (Map.Entry<?, ?> op : operators.entrySet()) {
      String name = String.valueOf(op.getKey());
      var make = FIELD_OPERATORS.get(name);
      if (make == null) {
        throw invalid(
            "unknown operator "
                + name
                + " on field '"
                + field
                + "'; expected one of "
                + FIELD_OPERATORS.keySet());
      }
      clauses.add(make.apply(field, requireValue(field, op.getValue())));
    }
    return clauses.size() == 1 ? clauses.getFirst() : Filters.and(clauses);
  }

  private static Object requireValue(String field, @Nullable Object v) {
    if (v == null) {
      throw invalid("field '" + field + "': null is not a filter value");
    }
    return v;
  }

  private static double number(String field, String operator, Object v) {
    if (!(v instanceof Number n)) {
      throw invalid("field '" + field + "': " + operator + " needs a number");
    }
    return n.doubleValue();
  }

  private static Collection<?> list(String field, String operator, Object v) {
    if (!(v instanceof List<?> l) || l.isEmpty()) {
      throw invalid("field '" + field + "': " + operator + " needs a non-empty list");
    }
    return l;
  }

  private static ServiceException invalid(String message) {
    return new ServiceException(ErrorCode.INVALID_FILTER, message);
  }
}

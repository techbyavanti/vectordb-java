package dev.vectordb;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.DoublePredicate;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Metadata filter builders. A filter is a predicate over one record's metadata. Missing keys never
 * match. Numeric comparisons never match non-numeric values.
 *
 * <p>Stateless and thread-safe. A returned predicate is thread-safe when its arguments are not
 * changed.
 */
public final class Filters {

  private Filters() {}

  /**
   * True when the value of {@code key} equals {@code value}. Numbers compare by value, so the
   * integer 10 equals the double 10.0.
   */
  public static Predicate<Map<String, Object>> equal(String key, Object value) {
    Objects.requireNonNull(key, "key");
    return meta -> meta.containsKey(key) && same(meta.get(key), value);
  }

  /** True when the value of {@code key} equals one of {@code values} (as in {@link #equal}). */
  public static Predicate<Map<String, Object>> in(String key, Collection<?> values) {
    Objects.requireNonNull(key, "key");
    List<?> copy = List.copyOf(values);
    return meta -> {
      if (!meta.containsKey(key)) {
        return false;
      }
      Object v = meta.get(key);
      for (Object candidate : copy) {
        if (same(v, candidate)) {
          return true;
        }
      }
      return false;
    };
  }

  /** True when the value of {@code key} is a number greater than {@code bound}. */
  public static Predicate<Map<String, Object>> greaterThan(String key, double bound) {
    return numeric(key, v -> v > bound);
  }

  /** True when the value of {@code key} is a number at least {@code bound}. */
  public static Predicate<Map<String, Object>> atLeast(String key, double bound) {
    return numeric(key, v -> v >= bound);
  }

  /** True when the value of {@code key} is a number less than {@code bound}. */
  public static Predicate<Map<String, Object>> lessThan(String key, double bound) {
    return numeric(key, v -> v < bound);
  }

  /** True when the value of {@code key} is a number at most {@code bound}. */
  public static Predicate<Map<String, Object>> atMost(String key, double bound) {
    return numeric(key, v -> v <= bound);
  }

  /** True when every clause matches. An empty list matches everything. */
  public static Predicate<Map<String, Object>> and(List<Predicate<Map<String, Object>>> clauses) {
    List<Predicate<Map<String, Object>>> copy = List.copyOf(clauses);
    return meta -> copy.stream().allMatch(p -> p.test(meta));
  }

  /** True when any clause matches. An empty list matches nothing. */
  public static Predicate<Map<String, Object>> or(List<Predicate<Map<String, Object>>> clauses) {
    List<Predicate<Map<String, Object>>> copy = List.copyOf(clauses);
    return meta -> copy.stream().anyMatch(p -> p.test(meta));
  }

  /** Equality, with numbers compared by value: integers exactly, other numbers as doubles. */
  private static boolean same(@Nullable Object a, @Nullable Object b) {
    if (a instanceof Number x && b instanceof Number y) {
      if (isIntegral(x) && isIntegral(y)) {
        return x.longValue() == y.longValue();
      }
      return x.doubleValue() == y.doubleValue();
    }
    return Objects.equals(a, b);
  }

  private static boolean isIntegral(Number n) {
    return n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
  }

  private static Predicate<Map<String, Object>> numeric(String key, DoublePredicate test) {
    Objects.requireNonNull(key, "key");
    return meta -> meta.get(key) instanceof Number n && test.test(n.doubleValue());
  }
}

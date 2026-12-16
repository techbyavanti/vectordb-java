package dev.vectordb;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Metadata filter builders. A filter is a predicate over one record's metadata. Missing keys never
 * match. Numeric comparisons never match non-numeric values.
 *
 * <p>The returned filters can also use the metadata index of a segment, when the collection indexes
 * the field (ADR-0004 decision 7). Other predicates work too, without the index.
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
    return new Equal(Objects.requireNonNull(key, "key"), value);
  }

  /** True when the value of {@code key} equals one of {@code values}. */
  public static Predicate<Map<String, Object>> in(String key, Collection<?> values) {
    Objects.requireNonNull(key, "key");
    return new In(key, List.copyOf(values).stream().map(v -> new Equal(key, v)).toList());
  }

  /** True when the value of {@code key} is a number above {@code bound}. */
  public static Predicate<Map<String, Object>> greaterThan(String key, double bound) {
    return new Range(key, bound, false, Double.POSITIVE_INFINITY, true);
  }

  /** True when the value of {@code key} is a number at or above {@code bound}. */
  public static Predicate<Map<String, Object>> atLeast(String key, double bound) {
    return new Range(key, bound, true, Double.POSITIVE_INFINITY, true);
  }

  /** True when the value of {@code key} is a number below {@code bound}. */
  public static Predicate<Map<String, Object>> lessThan(String key, double bound) {
    return new Range(key, Double.NEGATIVE_INFINITY, true, bound, false);
  }

  /** True when the value of {@code key} is a number at or below {@code bound}. */
  public static Predicate<Map<String, Object>> atMost(String key, double bound) {
    return new Range(key, Double.NEGATIVE_INFINITY, true, bound, true);
  }

  /** True when all clauses are true. */
  public static Predicate<Map<String, Object>> and(List<Predicate<Map<String, Object>>> clauses) {
    return new And(List.copyOf(clauses));
  }

  /** True when at least one clause is true. */
  public static Predicate<Map<String, Object>> or(List<Predicate<Map<String, Object>>> clauses) {
    return new Or(List.copyOf(clauses));
  }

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

  /** The index answer of {@code clause}, or null when it has none. */
  private static @Nullable RowMatch rowsOf(
      Predicate<Map<String, Object>> clause, MetadataIndex index) {
    return clause instanceof IndexableFilter f ? f.rows(index) : null;
  }

  private record Equal(String key, @Nullable Object value) implements IndexableFilter {
    @Override
    public boolean test(Map<String, Object> meta) {
      return meta.containsKey(key) && same(meta.get(key), value);
    }

    @Override
    public @Nullable RowMatch rows(MetadataIndex index) {
      FieldIndex field = index.field(key);
      return field == null ? null : field.equal(value);
    }
  }

  private record In(String key, List<Equal> values) implements IndexableFilter {
    @Override
    public boolean test(Map<String, Object> meta) {
      for (Equal e : values) {
        if (e.test(meta)) {
          return true;
        }
      }
      return false;
    }

    @Override
    public @Nullable RowMatch rows(MetadataIndex index) {
      return union(values, index);
    }
  }

  private record Range(
      String key, double lower, boolean lowerInclusive, double upper, boolean upperInclusive)
      implements IndexableFilter {
    Range {
      Objects.requireNonNull(key, "key");
    }

    @Override
    public boolean test(Map<String, Object> meta) {
      if (!(meta.get(key) instanceof Number n)) {
        return false;
      }
      double v = n.doubleValue();
      boolean aboveLower = lowerInclusive ? v >= lower : v > lower;
      boolean belowUpper = upperInclusive ? v <= upper : v < upper;
      return aboveLower && belowUpper;
    }

    @Override
    public @Nullable RowMatch rows(MetadataIndex index) {
      FieldIndex field = index.field(key);
      return field == null ? null : field.range(lower, lowerInclusive, upper, upperInclusive);
    }
  }

  private record And(List<Predicate<Map<String, Object>>> clauses) implements IndexableFilter {
    @Override
    public boolean test(Map<String, Object> meta) {
      for (Predicate<Map<String, Object>> p : clauses) {
        if (!p.test(meta)) {
          return false;
        }
      }
      return true;
    }

    /**
     * The intersection of the clauses that the index answers. When a clause has no answer, the
     * result can hold rows that do not match, so it is not exact.
     */
    @Override
    public @Nullable RowMatch rows(MetadataIndex index) {
      RowMatch result = null;
      boolean all = true;
      for (Predicate<Map<String, Object>> p : clauses) {
        RowMatch m = rowsOf(p, index);
        if (m == null) {
          all = false;
        } else {
          result = result == null ? m : result.and(m);
        }
      }
      return result == null || all ? result : result.inexact();
    }
  }

  private record Or(List<Predicate<Map<String, Object>>> clauses) implements IndexableFilter {
    @Override
    public boolean test(Map<String, Object> meta) {
      for (Predicate<Map<String, Object>> p : clauses) {
        if (p.test(meta)) {
          return true;
        }
      }
      return false;
    }

    /** The union of the clauses, when the index answers every clause; else null. */
    @Override
    public @Nullable RowMatch rows(MetadataIndex index) {
      return union(clauses, index);
    }
  }

  private static @Nullable RowMatch union(
      List<? extends Predicate<Map<String, Object>>> clauses, MetadataIndex index) {
    RowMatch result = null;
    for (Predicate<Map<String, Object>> p : clauses) {
      RowMatch m = rowsOf(p, index);
      if (m == null) {
        return null;
      }
      result = result == null ? m : result.or(m);
    }
    return result;
  }
}

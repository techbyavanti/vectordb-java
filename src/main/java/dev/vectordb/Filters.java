package dev.vectordb;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Metadata filter builders. A filter is a predicate over one record's metadata.
 * Missing keys never match. Numeric comparisons never match non-numeric values.
 */
public final class Filters {

    private Filters() {}

    public static Predicate<Map<String, Object>> equal(String key, Object value) {
        Objects.requireNonNull(key, "key");
        return meta -> meta.containsKey(key) && Objects.equals(meta.get(key), value);
    }

    public static Predicate<Map<String, Object>> in(String key, Collection<?> values) {
        Objects.requireNonNull(key, "key");
        List<?> copy = List.copyOf(values);
        return meta -> meta.containsKey(key) && copy.contains(meta.get(key));
    }

    public static Predicate<Map<String, Object>> greaterThan(String key, double bound) {
        return numeric(key, v -> v > bound);
    }

    public static Predicate<Map<String, Object>> lessThan(String key, double bound) {
        return numeric(key, v -> v < bound);
    }

    /** True when every clause matches. An empty list matches everything. */
    public static Predicate<Map<String, Object>> and(
            List<Predicate<Map<String, Object>>> clauses) {
        List<Predicate<Map<String, Object>>> copy = List.copyOf(clauses);
        return meta -> copy.stream().allMatch(p -> p.test(meta));
    }

    /** True when any clause matches. An empty list matches nothing. */
    public static Predicate<Map<String, Object>> or(
            List<Predicate<Map<String, Object>>> clauses) {
        List<Predicate<Map<String, Object>>> copy = List.copyOf(clauses);
        return meta -> copy.stream().anyMatch(p -> p.test(meta));
    }

    private static Predicate<Map<String, Object>> numeric(
            String key, java.util.function.DoublePredicate test) {
        Objects.requireNonNull(key, "key");
        return meta -> meta.get(key) instanceof Number n && test.test(n.doubleValue());
    }
}

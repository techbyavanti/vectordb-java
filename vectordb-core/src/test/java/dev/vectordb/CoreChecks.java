package dev.vectordb;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.Predicate;

/**
 * Plain-Java checks for the core. Runs with the JDK only (scripts/test.sh). Exits with status 1 if
 * any check fails.
 *
 * <p>The same checks run under JUnit 5 through {@code CoreChecksTest} (Maven and CI). This class
 * stays free of JUnit so {@code scripts/test.sh} can run it with the JDK only.
 */
public final class CoreChecks {

  private static int passed;
  private static int failed;
  private static final List<String> failures = new ArrayList<>();

  /** Every check, in run order. JUnit ({@code CoreChecksTest}) runs the same list. */
  static Map<String, Runnable> all() {
    Map<String, Runnable> m = new LinkedHashMap<>();
    m.put("cosineMatchesBruteForce", CoreChecks::cosineMatchesBruteForce);
    m.put("dotAndL2MatchBruteForce", CoreChecks::dotAndL2MatchBruteForce);
    m.put("upsertReplacesAndGetReturnsLatest", CoreChecks::upsertReplacesAndGetReturnsLatest);
    m.put("deleteRemovesFromSearchAndGet", CoreChecks::deleteRemovesFromSearchAndGet);
    m.put("deleteUnknownIdIsIgnored", CoreChecks::deleteUnknownIdIsIgnored);
    m.put("filtersOnlyReturnMatches", CoreChecks::filtersOnlyReturnMatches);
    m.put("filterOperators", CoreChecks::filterOperators);
    m.put("growsPastInitialCapacity", CoreChecks::growsPastInitialCapacity);
    m.put("kLargerThanSizeReturnsAll", CoreChecks::kLargerThanSizeReturnsAll);
    m.put("emptySearchReturnsNothing", CoreChecks::emptySearchReturnsNothing);
    m.put("invalidInputRejected", CoreChecks::invalidInputRejected);
    m.put("batchIsAllOrNothing", CoreChecks::batchIsAllOrNothing);
    m.put("storedCosineVectorsAreUnitLength", CoreChecks::storedCosineVectorsAreUnitLength);
    m.put("textIsStoredAndReplaced", CoreChecks::textIsStoredAndReplaced);
    return m;
  }

  /** Runs one check and returns the names of its failed assertions (empty when it passed). */
  static List<String> runOne(Runnable check) {
    failures.clear();
    check.run();
    return List.copyOf(failures);
  }

  public static void main(String[] args) {
    all().values().forEach(Runnable::run);
    System.out.println("passed=" + passed + " failed=" + failed);
    if (failed > 0) {
      System.exit(1);
    }
  }

  // ----- checks ----------------------------------------------------------

  static void cosineMatchesBruteForce() {
    Random rng = new Random(1);
    int n = 500, dim = 16;
    float[][] x = randomMatrix(rng, n, dim);
    float[] q = randomVector(rng, dim);

    VectorCollection col = new VectorCollection(dim, Metric.COSINE);
    col.upsert(records(x));
    List<String> got = ids(col.search(q, 10, null));

    float[] qn = unit(q);
    List<Integer> order = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      order.add(i);
    }
    order.sort((a, b) -> Double.compare(dot(unit(x[b]), qn), dot(unit(x[a]), qn)));
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      expected.add(String.valueOf(order.get(i)));
    }
    check(got.equals(expected), "cosine top-10 matches brute force");
  }

  static void dotAndL2MatchBruteForce() {
    Random rng = new Random(2);
    int n = 400, dim = 12;
    float[][] x = randomMatrix(rng, n, dim);
    float[] q = randomVector(rng, dim);

    VectorCollection dot = new VectorCollection(dim, Metric.DOT);
    dot.upsert(records(x));
    List<Integer> dotOrder = sortedIndices(n, (a, b) -> Double.compare(dot(x[b], q), dot(x[a], q)));
    check(ids(dot.search(q, 5, null)).equals(toIds(dotOrder, 5)), "dot top-5 matches brute force");

    VectorCollection l2 = new VectorCollection(dim, Metric.L2);
    l2.upsert(records(x));
    List<Integer> l2Order =
        sortedIndices(n, (a, b) -> Double.compare(sqDist(x[a], q), sqDist(x[b], q)));
    List<Hit> hits = l2.search(q, 5, null);
    check(ids(hits).equals(toIds(l2Order, 5)), "l2 top-5 matches brute force");
    check(hits.get(0).score() <= 0f, "l2 score is negative squared distance");
  }

  static void upsertReplacesAndGetReturnsLatest() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(List.of(new VectorRecord("a", new float[] {1, 0}, Map.of("v", 1))));
    col.upsert(List.of(new VectorRecord("a", new float[] {0, 1}, Map.of("v", 2))));
    check(col.size() == 1, "upsert of same id keeps one record");
    check(
        Objects.equals(col.get("a").orElseThrow().metadata().get("v"), 2),
        "get returns latest metadata");
    check(
        ids(col.search(new float[] {0, 1}, 5, null)).equals(List.of("a")),
        "search sees new vector");
  }

  static void textIsStoredAndReplaced() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(List.of(new VectorRecord("a", new float[] {1, 0}, Map.of(), "first")));
    check("first".equals(col.get("a").orElseThrow().text()), "get returns the text");
    col.upsert(List.of(new VectorRecord("a", new float[] {1, 0})));
    check(col.get("a").orElseThrow().text() == null, "an upsert without text clears it");
  }

  static void deleteRemovesFromSearchAndGet() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(
        List.of(
            new VectorRecord("a", new float[] {1, 0}), new VectorRecord("b", new float[] {0, 1})));
    check(col.delete(List.of("a")) == 1, "delete returns removed count");
    check(col.size() == 1, "size drops after delete");
    check(col.get("a").isEmpty(), "get returns empty after delete");
    check(
        ids(col.search(new float[] {1, 0}, 5, null)).equals(List.of("b")),
        "deleted record not searched");
  }

  static void deleteUnknownIdIsIgnored() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(List.of(new VectorRecord("a", new float[] {1, 0})));
    check(col.delete(List.of("missing")) == 0, "delete of unknown id removes nothing");
    check(col.size() == 1, "unknown delete leaves size unchanged");
  }

  static void filtersOnlyReturnMatches() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(
        List.of(
            new VectorRecord("a", new float[] {1, 0}, Map.of("category", "ml")),
            new VectorRecord("b", new float[] {0.9f, 0}, Map.of("category", "cooking")),
            new VectorRecord("c", new float[] {0.8f, 0}, Map.of("category", "ml"))));
    List<Hit> hits = col.search(new float[] {1, 0}, 5, Filters.equal("category", "ml"));
    check(ids(hits).equals(List.of("a", "c")), "equality filter returns only matches");
  }

  static void filterOperators() {
    Map<String, Object> m = Map.of("year", 2022, "lang", "fr");
    check(Filters.greaterThan("year", 2020).test(m), "greaterThan matches");
    check(!Filters.greaterThan("year", 2022).test(m), "greaterThan is strict");
    check(Filters.lessThan("year", 2023).test(m), "lessThan matches");
    check(Filters.in("lang", List.of("en", "fr")).test(m), "in matches");
    check(!Filters.in("lang", List.of("de")).test(m), "in rejects others");
    check(!Filters.equal("missing", 1).test(m), "missing key never matches");
    check(!Filters.greaterThan("lang", 0).test(m), "numeric filter rejects strings");
    Predicate<Map<String, Object>> both =
        Filters.and(List.of(Filters.equal("lang", "fr"), Filters.greaterThan("year", 2000)));
    check(both.test(m), "and matches when all clauses match");
    Predicate<Map<String, Object>> either =
        Filters.or(List.of(Filters.equal("lang", "de"), Filters.equal("lang", "fr")));
    check(either.test(m), "or matches when any clause matches");
  }

  static void growsPastInitialCapacity() {
    Random rng = new Random(3);
    int n = 1000, dim = 8;
    float[][] x = randomMatrix(rng, n, dim);
    VectorCollection col = new VectorCollection(dim, Metric.COSINE);
    for (int start = 0; start < n; start += 37) {
      int end = Math.min(start + 37, n);
      List<VectorRecord> batch = new ArrayList<>();
      for (int i = start; i < end; i++) {
        batch.add(new VectorRecord(String.valueOf(i), x[i]));
      }
      col.upsert(batch);
    }
    check(col.size() == n, "all records stored across growth steps");
    check(ids(col.search(x[123], 1, null)).equals(List.of("123")), "a stored vector finds itself");
  }

  static void kLargerThanSizeReturnsAll() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    col.upsert(
        List.of(
            new VectorRecord("a", new float[] {1, 0}), new VectorRecord("b", new float[] {0, 1})));
    check(col.search(new float[] {1, 1}, 50, null).size() == 2, "k larger than size returns all");
  }

  static void emptySearchReturnsNothing() {
    VectorCollection col = new VectorCollection(3, Metric.COSINE);
    check(col.search(new float[] {1, 0, 0}, 5, null).isEmpty(), "empty collection returns no hits");
  }

  @SuppressWarnings("NullAway") // passes null on purpose to check that it is rejected
  static void invalidInputRejected() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    check(
        throwsIae(() -> col.upsert(List.of(new VectorRecord("", new float[] {1, 0})))),
        "empty id rejected");
    check(
        throwsIae(() -> col.upsert(List.of(new VectorRecord("x", new float[] {1, 0, 0})))),
        "wrong dim rejected");
    check(
        throwsIae(() -> col.upsert(List.of(new VectorRecord("x", new float[] {Float.NaN, 0})))),
        "NaN rejected");
    check(throwsIae(() -> col.search(new float[] {1, 0}, 0, null)), "k of zero rejected");
    check(throwsIae(() -> col.search(new float[] {1, 0, 0}, 1, null)), "wrong query dim rejected");
    check(
        throwsIae(() -> new VectorCollection(2, Metric.DOT).search(null, 1, null)),
        "null query rejected");
  }

  static void batchIsAllOrNothing() {
    VectorCollection col = new VectorCollection(2, Metric.DOT);
    boolean threw =
        throwsIae(() ->
            col.upsert(
                List.of(
                    new VectorRecord("good", new float[] {1, 0}),
                    new VectorRecord("bad", new float[] {1}))));
    check(threw && col.size() == 0, "invalid batch writes nothing");
  }

  static void storedCosineVectorsAreUnitLength() {
    VectorCollection col = new VectorCollection(2, Metric.COSINE);
    col.upsert(List.of(new VectorRecord("a", new float[] {3, 4})));
    float[] v = col.get("a").orElseThrow().vector();
    check(Math.abs(Math.hypot(v[0], v[1]) - 1.0) < 1e-6, "cosine vectors are stored unit-length");
  }

  // ----- helpers ---------------------------------------------------------

  static float[][] randomMatrix(Random rng, int n, int dim) {
    float[][] x = new float[n][];
    for (int i = 0; i < n; i++) {
      x[i] = randomVector(rng, dim);
    }
    return x;
  }

  static float[] randomVector(Random rng, int dim) {
    float[] v = new float[dim];
    for (int i = 0; i < dim; i++) {
      v[i] = (float) rng.nextGaussian();
    }
    return v;
  }

  static List<VectorRecord> records(float[][] x) {
    List<VectorRecord> out = new ArrayList<>(x.length);
    for (int i = 0; i < x.length; i++) {
      out.add(new VectorRecord(String.valueOf(i), x[i]));
    }
    return out;
  }

  static List<Integer> sortedIndices(int n, java.util.Comparator<Integer> cmp) {
    List<Integer> order = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      order.add(i);
    }
    order.sort(cmp);
    return order;
  }

  static List<String> toIds(List<Integer> order, int k) {
    List<String> out = new ArrayList<>(k);
    for (int i = 0; i < k; i++) {
      out.add(String.valueOf(order.get(i)));
    }
    return out;
  }

  static List<String> ids(List<Hit> hits) {
    List<String> out = new ArrayList<>(hits.size());
    for (Hit h : hits) {
      out.add(h.id());
    }
    return out;
  }

  static float[] unit(float[] v) {
    float[] c = v.clone();
    VectorMath.normalizeInPlace(c);
    return c;
  }

  static double dot(float[] a, float[] b) {
    double s = 0;
    for (int i = 0; i < a.length; i++) {
      s += (double) a[i] * b[i];
    }
    return s;
  }

  static double sqDist(float[] a, float[] b) {
    double s = 0;
    for (int i = 0; i < a.length; i++) {
      double d = a[i] - b[i];
      s += d * d;
    }
    return s;
  }

  static boolean throwsIae(Runnable r) {
    try {
      r.run();
      return false;
    } catch (IllegalArgumentException | NullPointerException e) {
      return true;
    }
  }

  static void check(boolean condition, String name) {
    if (condition) {
      passed++;
    } else {
      failed++;
      failures.add(name);
      System.out.println("FAIL: " + name);
    }
  }
}

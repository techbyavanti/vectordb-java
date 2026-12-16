package dev.vectordb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The index of one metadata field in one segment (ADR-0004 decision 7). Strings and booleans map to
 * the rows that hold each value, as an inverted index (Qdrant keyword and bool indexes). Numbers
 * are sorted with their rows, so a range is two binary searches (Qdrant numeric index, Lucene
 * points). Lists, maps, and NaN are not indexed: no equality or range filter matches them.
 *
 * <p>Comparisons follow {@link Filters}: numbers compare as {@code double} values. Immutable and
 * thread-safe after construction.
 */
final class FieldIndex {

  /** Integers above this magnitude are not exact as {@code double} values. */
  private static final double EXACT_LONG_LIMIT = 0x1p53;

  private final int segmentRows;
  private final Map<String, int[]> strings;
  private final int[] trueRows;
  private final int[] falseRows;
  private final double[] numbers;
  private final int[] numberRows;

  private FieldIndex(
      int segmentRows,
      Map<String, int[]> strings,
      int[] trueRows,
      int[] falseRows,
      double[] numbers,
      int[] numberRows) {
    this.segmentRows = segmentRows;
    this.strings = strings;
    this.trueRows = trueRows;
    this.falseRows = falseRows;
    this.numbers = numbers;
    this.numberRows = numberRows;
  }

  /**
   * Rows whose value equals {@code value} as {@link Filters#equal} compares, or null when the index
   * cannot answer for this type of value (a list, a map, or null).
   */
  @Nullable RowMatch equal(@Nullable Object value) {
    return switch (value) {
      case String s -> exact(strings.getOrDefault(s, EMPTY));
      case Boolean b -> exact(b ? trueRows : falseRows);
      case Number n -> numberEqual(n);
      case null, default -> null;
    };
  }

  /**
   * Rows with a number in the range. A NaN bound matches no row, as the comparisons in {@link
   * Filters} do.
   */
  RowMatch range(double lower, boolean lowerInclusive, double upper, boolean upperInclusive) {
    if (Double.isNaN(lower) || Double.isNaN(upper)) {
      return exact(EMPTY);
    }
    int from = lowerInclusive ? firstAtLeast(lower) : firstAbove(lower);
    int to = upperInclusive ? firstAbove(upper) : firstAtLeast(upper);
    BitSet rows = new BitSet(segmentRows);
    for (int i = from; i < to; i++) {
      rows.set(numberRows[i]);
    }
    return new RowMatch(rows, true);
  }

  private RowMatch numberEqual(Number n) {
    double d = n.doubleValue();
    RowMatch match = range(d, true, d, true);
    boolean integral =
        n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
    // Two long values above 2^53 can map to one double; the filter checks such rows again.
    return integral && Math.abs(d) >= EXACT_LONG_LIMIT ? match.inexact() : match;
  }

  private RowMatch exact(int[] rowList) {
    BitSet rows = new BitSet(segmentRows);
    for (int row : rowList) {
      rows.set(row);
    }
    return new RowMatch(rows, true);
  }

  /** Index of the first number that is at least {@code bound}. */
  private int firstAtLeast(double bound) {
    int lo = 0;
    int hi = numbers.length;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (numbers[mid] < bound) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }

  /** Index of the first number above {@code bound}. */
  private int firstAbove(double bound) {
    int lo = 0;
    int hi = numbers.length;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (numbers[mid] <= bound) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }

  private static final int[] EMPTY = new int[0];

  /** Collects the values of one field, row by row in ascending order, then builds the index. */
  static final class Builder {
    private final Map<String, IntList> strings = new HashMap<>();
    private final IntList trueRows = new IntList();
    private final IntList falseRows = new IntList();
    private final List<double[]> numberPairs = new ArrayList<>();

    /** Adds the value of the field in {@code row}; rows must come in ascending order. */
    void add(int row, Object value) {
      switch (value) {
        case String s -> strings.computeIfAbsent(s, key -> new IntList()).add(row);
        case Boolean b -> (b ? trueRows : falseRows).add(row);
        case Number n when !Double.isNaN(n.doubleValue()) ->
            numberPairs.add(new double[] {n.doubleValue(), row});
        default -> {
          // lists, maps, and NaN: no equality or range filter matches them
        }
      }
    }

    FieldIndex build(int segmentRows) {
      Map<String, int[]> stringRows = new HashMap<>(strings.size() * 2);
      strings.forEach((value, rows) -> stringRows.put(value, rows.toArray()));
      numberPairs.sort((a, b) -> Double.compare(a[0], b[0]));
      double[] numbers = new double[numberPairs.size()];
      int[] rows = new int[numberPairs.size()];
      for (int i = 0; i < numbers.length; i++) {
        numbers[i] = numberPairs.get(i)[0];
        rows[i] = (int) numberPairs.get(i)[1];
      }
      return new FieldIndex(
          segmentRows, stringRows, trueRows.toArray(), falseRows.toArray(), numbers, rows);
    }
  }

  /** A growable list of {@code int} values, without boxing. */
  private static final class IntList {
    private int[] values = new int[4];
    private int size;

    void add(int v) {
      if (size == values.length) {
        values = Arrays.copyOf(values, size * 2);
      }
      values[size++] = v;
    }

    int[] toArray() {
      return Arrays.copyOf(values, size);
    }
  }
}

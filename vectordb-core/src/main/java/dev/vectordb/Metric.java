package dev.vectordb;

import java.util.Arrays;
import java.util.Locale;

/**
 * Similarity metrics. Every score is "higher is more similar". Immutable and thread-safe.
 *
 * <ul>
 *   <li>{@link #COSINE}: dot product of unit vectors. Stored vectors are normalized on insert.
 *   <li>{@link #DOT}: raw dot product.
 *   <li>{@link #L2}: negative squared Euclidean distance. Ranks the same as distance.
 * </ul>
 *
 * <p>Each constant states its own properties, so code that stores or scores vectors asks the metric
 * and does not test for a constant.
 */
public enum Metric {
  COSINE(true, false),
  DOT(false, false),
  L2(false, true);

  private final boolean normalizesVectors;
  private final boolean distance;

  Metric(boolean normalizesVectors, boolean distance) {
    this.normalizesVectors = normalizesVectors;
    this.distance = distance;
  }

  /**
   * Parses a metric name, ignoring case ({@code cosine}, {@code dot}, {@code l2}).
   *
   * @throws IllegalArgumentException if the name is not a metric
   */
  public static Metric parse(String name) {
    try {
      return valueOf(name.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "unknown metric: " + name + " (expected one of " + Arrays.toString(values()) + ")", e);
    }
  }

  /** True when vectors are scaled to unit length before they are stored or compared. */
  public boolean normalizesVectors() {
    return normalizesVectors;
  }

  /**
   * True when the score is a negative squared distance, so scoring needs the squared norms of both
   * vectors as well as their dot product.
   */
  public boolean isDistance() {
    return distance;
  }

  /**
   * A copy of {@code vector} ready to store or to use as a query: scaled to unit length when this
   * metric {@linkplain #normalizesVectors() normalizes}. The input is not changed.
   */
  public float[] prepare(float[] vector) {
    float[] copy = vector.clone();
    if (normalizesVectors) {
      VectorMath.normalizeInPlace(copy);
    }
    return copy;
  }

  /**
   * The metric that scores vectors after {@link #prepare}: {@link #DOT} for {@link #COSINE} (unit
   * vectors), else this metric.
   */
  public Metric onPreparedVectors() {
    return normalizesVectors ? DOT : this;
  }
}

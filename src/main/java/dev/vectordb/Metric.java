package dev.vectordb;

/**
 * Similarity metrics. Every score is "higher is more similar".
 *
 * <ul>
 *   <li>{@link #COSINE}: dot product of unit vectors. Stored vectors are normalized on insert.</li>
 *   <li>{@link #DOT}: raw dot product.</li>
 *   <li>{@link #L2}: negative squared Euclidean distance. Ranks the same as distance.</li>
 * </ul>
 */
public enum Metric {
    COSINE,
    DOT,
    L2;

    public static Metric parse(String name) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "cosine" -> COSINE;
            case "dot" -> DOT;
            case "l2" -> L2;
            default -> throw new IllegalArgumentException("unknown metric: " + name);
        };
    }
}

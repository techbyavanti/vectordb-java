package dev.vectordb;

/**
 * How {@link DurableCollection#searchHybrid} fuses the vector and keyword lists (ADR-0006).
 * Immutable and thread-safe.
 *
 * @param rrfK the RRF constant {@code k}, at least 1
 * @param candidateK results taken from each list, at least the requested {@code k}
 * @param vectorWeight RRF weight of the vector list, finite and not negative
 * @param keywordWeight RRF weight of the keyword list, finite and not negative
 */
public record FusionOptions(int rrfK, int candidateK, double vectorWeight, double keywordWeight) {

  /** Default candidates per list (ADR-0006). */
  public static final int DEFAULT_CANDIDATE_K = 100;

  /**
   * RRF k = 10, 100 candidates from each list, keyword weight 0.4. Measured on BEIR SciFact,
   * NFCorpus, and FiQA with BGE-base embeddings: better than vector search alone on all three,
   * while equal-weight RRF with k = 60 is worse on all three (ADR-0006).
   */
  public static final FusionOptions DEFAULT = new FusionOptions(10, DEFAULT_CANDIDATE_K, 1, 0.4);

  public FusionOptions {
    if (rrfK < 1 || candidateK < 1) {
      throw new IllegalArgumentException("rrfK and candidateK must be at least 1");
    }
    if (!(vectorWeight >= 0 && Double.isFinite(vectorWeight))
        || !(keywordWeight >= 0 && Double.isFinite(keywordWeight))) {
      throw new IllegalArgumentException("weights must be finite and not negative");
    }
  }

  public FusionOptions withRrfK(int rrfK) {
    return new FusionOptions(rrfK, candidateK, vectorWeight, keywordWeight);
  }

  public FusionOptions withCandidateK(int candidateK) {
    return new FusionOptions(rrfK, candidateK, vectorWeight, keywordWeight);
  }

  public FusionOptions withWeights(double vectorWeight, double keywordWeight) {
    return new FusionOptions(rrfK, candidateK, vectorWeight, keywordWeight);
  }
}

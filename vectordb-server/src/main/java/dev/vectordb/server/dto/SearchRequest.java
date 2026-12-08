package dev.vectordb.server.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code POST /v1/collections/{name}/search}.
 *
 * @param k the number of results (default 10)
 * @param filter metadata filter in the operator syntax of ADR-0009, or absent for all records
 */
@SuppressWarnings("ArrayRecordComponent") // A JSON body; the array is not shared.
public record SearchRequest(
    @NotNull SearchMode mode,
    float @Nullable [] vector,
    @Nullable String text,
    @Nullable @Positive Integer k,
    @Nullable Map<String, Object> filter,
    @Nullable @Valid FusionSettings fusion) {

  /** Results when {@code k} is absent. */
  public static final int DEFAULT_K = 10;

  /** {@code k}, or {@link #DEFAULT_K} when absent. */
  public int effectiveK() {
    return k == null ? DEFAULT_K : k;
  }
}

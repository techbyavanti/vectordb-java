package dev.vectordb.server.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code POST /v1/collections/{name}/records/scroll} (ADR-0009).
 *
 * @param after the {@code next} ID of the previous page, or absent for the first page
 * @param limit the largest number of records in the page (default 10, at most the batch limit)
 * @param filter metadata filter in the operator syntax of ADR-0009, or absent for all records
 * @param withVectors true to include the vectors (default false, as in Qdrant)
 */
public record ScrollRequest(
    @Nullable @Size(max = 512) String after,
    @Nullable @Positive Integer limit,
    @Nullable Map<String, Object> filter,
    @Nullable Boolean withVectors) {

  /** Records in a page when {@code limit} is absent. */
  public static final int DEFAULT_LIMIT = 10;

  /** Returns true when the response includes the vectors. */
  public boolean includesVectors() {
    return Boolean.TRUE.equals(withVectors);
  }
}

package dev.vectordb.server.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code PUT /v1/collections/{name}}.
 *
 * @param dim the number of dimensions of every vector
 * @param metric {@code cosine}, {@code dot}, or {@code l2}
 * @param storage {@code float32} (default) or {@code int8}
 * @param indexedFields metadata fields with an index for filters (ADR-0004 decision 7); none by
 *     default. They are fixed when the collection is created.
 */
public record CreateCollectionRequest(
    @Positive @Max(65_536) int dim,
    @NotNull @Pattern(regexp = "(?i)cosine|dot|l2") String metric,
    @Nullable @Pattern(regexp = "(?i)float32|int8") String storage,
    @Nullable @Size(max = 32) List<@NotBlank @Size(max = 256) @Pattern(regexp = "[^\\n]*") String> indexedFields) {

  /** The indexed fields, or an empty set when absent. */
  public Set<String> indexedFieldSet() {
    return indexedFields == null ? Set.of() : Set.copyOf(indexedFields);
  }
}

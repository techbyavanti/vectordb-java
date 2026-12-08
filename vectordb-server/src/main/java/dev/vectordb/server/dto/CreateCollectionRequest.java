package dev.vectordb.server.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code PUT /v1/collections/{name}}.
 *
 * @param dim the number of dimensions of every vector
 * @param metric {@code cosine}, {@code dot}, or {@code l2}
 * @param storage {@code float32} (default) or {@code int8}
 */
public record CreateCollectionRequest(
    @Positive @Max(65_536) int dim,
    @NotNull @Pattern(regexp = "(?i)cosine|dot|l2") String metric,
    @Nullable @Pattern(regexp = "(?i)float32|int8") String storage) {}

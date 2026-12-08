package dev.vectordb.server.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.jspecify.annotations.Nullable;

/** Optional fusion settings of a hybrid search; an absent value takes the default (ADR-0006). */
public record FusionSettings(
    @Nullable @Positive Integer rrfK,
    @Nullable @Positive Integer candidateK,
    @Nullable @PositiveOrZero Double vectorWeight,
    @Nullable @PositiveOrZero Double keywordWeight) {}

package dev.vectordb.server.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Body of {@code PUT /v1/collections/{name}/records}. All records commit together. */
public record UpsertRequest(@NotEmpty List<@Valid @NotNull RecordDto> records) {}

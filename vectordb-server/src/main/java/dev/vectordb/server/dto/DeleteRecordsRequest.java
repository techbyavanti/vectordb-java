package dev.vectordb.server.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/** Body of {@code POST /v1/collections/{name}/records/delete}. */
public record DeleteRecordsRequest(@NotEmpty List<@NotBlank String> ids) {}

package dev.vectordb.server.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One record, in an upsert request and in a get response.
 *
 * @param metadata JSON object with strings, numbers, booleans, lists, and objects
 * @param text optional text for keyword search (ADR-0006)
 */
@SuppressWarnings("ArrayRecordComponent") // A JSON body; the array is not shared.
public record RecordDto(
    @NotBlank @Size(max = 512) String id,
    @NotNull float[] vector,
    @Nullable Map<String, Object> metadata,
    @Nullable String text) {}

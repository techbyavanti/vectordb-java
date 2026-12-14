package dev.vectordb.server.dto;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One record in a scroll response.
 *
 * @param vector the vector, or null when the request did not ask for vectors
 * @param text the text for keyword search, or null when the record has none
 */
@SuppressWarnings("ArrayRecordComponent") // A JSON body; the array is not shared.
public record ScrolledRecordDto(
    String id, float @Nullable [] vector, Map<String, Object> metadata, @Nullable String text) {}

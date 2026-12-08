package dev.vectordb.server.dto;

import java.util.Map;

/** One search result. Higher {@code score} is better; the scale depends on the mode. */
public record HitDto(String id, float score, Map<String, Object> metadata) {}

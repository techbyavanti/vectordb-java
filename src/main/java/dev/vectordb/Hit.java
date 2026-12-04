package dev.vectordb;

import java.util.Map;

/** A search result. Higher {@code score} means more similar. */
public record Hit(String id, float score, Map<String, Object> metadata) {}

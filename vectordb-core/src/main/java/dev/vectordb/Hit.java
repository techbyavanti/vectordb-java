package dev.vectordb;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A search result. Higher {@code score} means more similar. Immutable and thread-safe: the metadata
 * is an unmodifiable copy.
 */
public record Hit(String id, float score, Map<String, Object> metadata) {

  public Hit {
    Objects.requireNonNull(id, "id");
    metadata = Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
  }
}

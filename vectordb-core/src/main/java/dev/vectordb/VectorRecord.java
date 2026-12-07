package dev.vectordb;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A stored item: an ID, a vector, and metadata.
 *
 * <p>The vector array is not copied here. The collection copies it on write, so callers can reuse
 * their arrays after the call returns.
 */
@SuppressWarnings("ArrayRecordComponent") // Vectors are large; see the class comment.
public record VectorRecord(String id, float[] vector, Map<String, Object> metadata) {

  public VectorRecord {
    metadata =
        metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
  }

  public VectorRecord(String id, float[] vector) {
    this(id, vector, Map.of());
  }
}

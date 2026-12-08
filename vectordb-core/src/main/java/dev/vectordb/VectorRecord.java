package dev.vectordb;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A stored item: an ID, a vector, metadata, and optional text.
 *
 * <p>The text is stored with the record (write-ahead log and records table) for keyword search
 * (Phase 2). It is not part of vector search.
 *
 * <p>The vector array is not copied here. The collection copies it on write, so callers can reuse
 * their arrays after the call returns. Apart from that array, a record is immutable; it is
 * thread-safe when no thread changes the array.
 */
@SuppressWarnings("ArrayRecordComponent") // Vectors are large; see the class comment.
public record VectorRecord(
    String id, float[] vector, Map<String, Object> metadata, @Nullable String text) {

  public VectorRecord {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(vector, "vector");
    metadata =
        metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
  }

  /** A record without text. */
  public VectorRecord(String id, float[] vector, Map<String, Object> metadata) {
    this(id, vector, metadata, null);
  }

  /** A record without metadata and text. */
  public VectorRecord(String id, float[] vector) {
    this(id, vector, Map.of(), null);
  }
}

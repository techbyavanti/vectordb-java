package dev.vectordb.storage;

import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** One operation in a write-ahead log batch. Operation {@code i} has sequence {@code first + i}. */
public sealed interface WalOperation {

  /** Record ID that the operation applies to. */
  String id();

  /**
   * Insert or replace a record.
   *
   * <p>The vector array is not copied. Callers must not change it after they pass it in.
   *
   * @param metadata values must be {@code Boolean}, {@code Integer}, {@code Long}, {@code Float},
   *     {@code Double}, {@code String}, or a {@code List} or {@code Map} of these
   */
  @SuppressWarnings("ArrayRecordComponent") // Vectors are large; copies cost time on the hot path.
  record Upsert(String id, float[] vector, Map<String, Object> metadata, @Nullable String text)
      implements WalOperation {
    public Upsert {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(vector, "vector");
      Objects.requireNonNull(metadata, "metadata");
    }
  }

  /** Delete a record. Deleting a missing ID is not an error. */
  record Delete(String id) implements WalOperation {
    public Delete {
      Objects.requireNonNull(id, "id");
    }
  }
}

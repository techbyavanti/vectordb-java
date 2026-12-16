package dev.vectordb;

import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The metadata index of one segment: one {@link FieldIndex} for each indexed field of the
 * collection (ADR-0004 decision 7). It is built in memory from the metadata of the segment rows,
 * once for each open segment, because segments never change. Immutable and thread-safe.
 */
final class MetadataIndex {

  /** The index of a collection without indexed fields. */
  static final MetadataIndex NONE = new MetadataIndex(Map.of());

  private final Map<String, FieldIndex> fields;

  private MetadataIndex(Map<String, FieldIndex> fields) {
    this.fields = fields;
  }

  /** The metadata of one row. */
  @FunctionalInterface
  interface RowMetadata {
    Map<String, Object> read(int row) throws IOException;
  }

  /** Reads the metadata of every row of {@code segment} once and indexes {@code fieldNames}. */
  static MetadataIndex build(Segment segment, Set<String> fieldNames) throws IOException {
    return build(
        segment.rows(), row -> MetadataCodec.decode(segment.metadataBytes(row)), fieldNames);
  }

  /**
   * Reads the metadata of rows {@code 0} to {@code rows - 1} once and indexes {@code fieldNames}.
   */
  static MetadataIndex build(int rows, RowMetadata metadataOf, Set<String> fieldNames)
      throws IOException {
    if (fieldNames.isEmpty()) {
      return NONE;
    }
    Map<String, FieldIndex.Builder> builders = new HashMap<>();
    for (String name : fieldNames) {
      builders.put(name, new FieldIndex.Builder());
    }
    for (int row = 0; row < rows; row++) {
      Map<String, Object> metadata = metadataOf.read(row);
      for (Map.Entry<String, FieldIndex.Builder> b : builders.entrySet()) {
        Object value = metadata.get(b.getKey());
        if (value != null) {
          b.getValue().add(row, value);
        }
      }
    }
    Map<String, FieldIndex> built = new HashMap<>();
    builders.forEach((name, b) -> built.put(name, b.build(rows)));
    return new MetadataIndex(Map.copyOf(built));
  }

  /** The index of {@code field}, or null when the field is not indexed. */
  @Nullable FieldIndex field(String field) {
    return fields.get(field);
  }
}

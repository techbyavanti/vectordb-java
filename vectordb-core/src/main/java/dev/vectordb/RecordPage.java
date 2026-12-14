package dev.vectordb;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a scroll through the records of a collection, in ID order ({@link
 * DurableCollection#scroll}). Immutable and thread-safe when no thread changes the vector arrays.
 *
 * @param records the records of this page, in ID order
 * @param next the ID to pass as {@code after} for the next page, or null when this is the last page
 */
public record RecordPage(List<VectorRecord> records, @Nullable String next) {

  public RecordPage {
    records = List.copyOf(records);
  }

  /** Returns true when no page follows this one. */
  public boolean isLast() {
    return next == null;
  }
}

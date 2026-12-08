package dev.vectordb.storage;

import java.util.List;
import java.util.Objects;

/**
 * One WAL frame as operations: operation {@code i} has sequence number {@code firstSequence + i}.
 *
 * @param firstSequence sequence number of the first operation, at least 1
 * @param operations the operations, at least one
 *     <p>Immutable and thread-safe when the operations it holds are not changed.
 */
public record WalBatch(long firstSequence, List<WalOperation> operations) {
  public WalBatch {
    if (firstSequence < 1) {
      throw new IllegalArgumentException("firstSequence must be at least 1: " + firstSequence);
    }
    operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
    if (operations.isEmpty()) {
      throw new IllegalArgumentException("a batch has at least one operation");
    }
  }

  /** Sequence number of the last operation. */
  public long lastSequence() {
    return firstSequence + operations.size() - 1;
  }
}

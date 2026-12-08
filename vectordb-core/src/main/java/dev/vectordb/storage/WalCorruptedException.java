package dev.vectordb.storage;

import java.io.IOException;
import java.nio.file.Path;

/**
 * A write-ahead log file has a bad frame that is not a torn last frame. The collection does not
 * open, because replay would lose acknowledged writes in silence.
 *
 * <p>Like other exceptions, not meant to be shared between threads.
 */
public final class WalCorruptedException extends IOException {

  private static final long serialVersionUID = 1L;

  private final long offset;

  WalCorruptedException(Path file, long offset, String reason) {
    super("corrupt WAL frame in " + file + " at byte " + offset + ": " + reason);
    this.offset = offset;
  }

  /** Byte offset of the bad frame in the file. */
  public long offset() {
    return offset;
  }
}

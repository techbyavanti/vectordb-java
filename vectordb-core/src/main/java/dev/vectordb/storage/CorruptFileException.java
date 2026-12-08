package dev.vectordb.storage;

import java.io.IOException;
import java.nio.file.Path;

/**
 * A storage file has a bad header, footer, or checksum. The collection does not open.
 *
 * <p>Like other exceptions, not meant to be shared between threads.
 */
public final class CorruptFileException extends IOException {

  private static final long serialVersionUID = 1L;

  CorruptFileException(Path file, String reason) {
    super("corrupt file " + file + ": " + reason);
  }
}

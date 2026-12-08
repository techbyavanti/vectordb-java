package dev.vectordb;

import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A reference-counted open segment (ADR-0001, P5). The collection holds one reference, and each
 * snapshot that uses the segment holds one more. The file is closed, and deleted after {@link
 * #retire}, when the last reference is released. Thread-safe.
 */
final class SegmentRef {
  final Segment segment;
  private final Path file;
  private final AtomicInteger refs = new AtomicInteger(1); // the collection's own reference
  private volatile boolean deleteFile;

  SegmentRef(Segment segment, Path file) {
    this.segment = segment;
    this.file = file;
  }

  void acquire() {
    if (refs.getAndIncrement() <= 0) {
      throw new IllegalStateException("segment " + segment.id() + " is already closed");
    }
  }

  void release() throws IOException {
    if (refs.decrementAndGet() == 0) {
      segment.close();
      if (deleteFile) {
        Files.deleteIfExists(file);
      }
    }
  }

  /** Drops the collection's reference; the file goes when the last snapshot releases it. */
  void retire() throws IOException {
    deleteFile = true;
    release();
  }
}

package dev.vectordb;

import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A reference-counted open segment (ADR-0001, P5). The collection holds one reference, and each
 * snapshot that uses the segment holds one more. The file is closed, and deleted after {@link
 * #retire}, when the last reference is released. It also holds the metadata index of the segment,
 * built on first use (ADR-0004 decision 7). Thread-safe.
 */
final class SegmentRef {
  final Segment segment;
  private final Path file;
  private final AtomicInteger refs = new AtomicInteger(1); // the collection's own reference
  private volatile boolean deleteFile;
  private final Set<String> indexedFields;
  private volatile @Nullable MetadataIndex index;

  SegmentRef(Segment segment, Path file, Set<String> indexedFields) {
    this.segment = segment;
    this.file = file;
    this.indexedFields = Set.copyOf(indexedFields);
  }

  /**
   * The metadata index of the segment. The first call builds it (one read of the metadata of each
   * row); other threads wait for that build. The caller holds a reference.
   */
  MetadataIndex index() throws IOException {
    MetadataIndex i = index;
    if (i == null) {
      synchronized (this) {
        i = index;
        if (i == null) {
          i = MetadataIndex.build(segment, indexedFields);
          index = i;
        }
      }
    }
    return i;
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

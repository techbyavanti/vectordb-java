package dev.vectordb.storage;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Appends frames to one new write-ahead log file (ADR-0001, decision 1).
 *
 * <p>Group commit: call {@link #append} for each batch, then {@link #sync} one time. A frame is
 * durable only after {@code sync} returns. Each memtable has its own WAL file; the file is deleted
 * after the flush of that memtable is committed, never truncated.
 *
 * <p>This class is not thread-safe. The single writer thread of a collection owns it.
 */
public final class WalWriter implements Closeable {

  private final Path file;
  private final FileChannel channel;
  private long lastSequence;
  private long bytesWritten;

  private WalWriter(Path file, FileChannel channel, long lastSequence) {
    this.file = file;
    this.channel = channel;
    this.lastSequence = lastSequence;
  }

  /**
   * Creates a new WAL file in {@code dir} for frames that start at {@code firstSequence}, and
   * forces the directory so that the new file name is durable.
   *
   * @throws java.nio.file.FileAlreadyExistsException if the file exists
   * @throws IllegalArgumentException if {@code firstSequence} is less than 1
   */
  public static WalWriter create(Path dir, long firstSequence) throws IOException {
    Objects.requireNonNull(dir, "dir");
    if (firstSequence < 1) {
      throw new IllegalArgumentException("firstSequence must be at least 1: " + firstSequence);
    }
    Path file = dir.resolve(WalFormat.fileName(firstSequence));
    FileChannel channel =
        FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    try {
      FileSync.forceDirectory(dir);
    } catch (IOException e) {
      channel.close();
      throw e;
    }
    return new WalWriter(file, channel, firstSequence - 1);
  }

  /** Path of the WAL file. */
  public Path file() {
    return file;
  }

  /** Bytes written to the file so far. */
  public long bytesWritten() {
    return bytesWritten;
  }

  /** Highest sequence number appended so far, or the first sequence number minus 1. */
  public long lastSequence() {
    return lastSequence;
  }

  /**
   * Writes one frame. The frame is not durable until {@link #sync} returns.
   *
   * @param firstSequence sequence number of the first operation in {@code payload}; must be higher
   *     than every sequence number already appended
   * @param operationCount number of operations in the payload, at least 1
   * @throws IllegalArgumentException if the sequence number does not increase, the count is less
   *     than 1, or the payload is larger than 64 MiB
   */
  public void append(long firstSequence, int operationCount, byte[] payload) throws IOException {
    Objects.requireNonNull(payload, "payload");
    if (firstSequence <= lastSequence) {
      throw new IllegalArgumentException(
          "firstSequence " + firstSequence + " must be above " + lastSequence);
    }
    if (operationCount < 1) {
      throw new IllegalArgumentException("operationCount must be at least 1: " + operationCount);
    }
    if (payload.length > WalFormat.MAX_PAYLOAD_BYTES) {
      throw new IllegalArgumentException("payload larger than 64 MiB: " + payload.length);
    }
    byte[] frame = new byte[WalFormat.HEADER_BYTES + payload.length + WalFormat.TRAILER_BYTES];
    ByteBuffer buf = ByteBuffer.wrap(frame).order(WalFormat.ORDER);
    buf.putInt(WalFormat.MAGIC)
        .putInt(payload.length)
        .putLong(firstSequence)
        .putInt(operationCount);
    buf.putInt(WalFormat.crc32c(frame, 0, WalFormat.HEADER_CRC_OFFSET));
    buf.put(payload);
    buf.putInt(WalFormat.crc32c(payload, 0, payload.length));
    buf.flip();
    while (buf.hasRemaining()) {
      channel.write(buf);
    }
    bytesWritten += frame.length;
    lastSequence = firstSequence + operationCount - 1;
  }

  /** Forces all appended frames to stable storage (one {@code fsync} for the whole group). */
  public void sync() throws IOException {
    channel.force(false);
  }

  /** Forces and closes the file. */
  @Override
  public void close() throws IOException {
    try (channel) {
      channel.force(false);
    }
  }
}

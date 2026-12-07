package dev.vectordb.storage;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Replays one write-ahead log file (ADR-0001, decision 1).
 *
 * <p>Replay rule. The last frame is torn, and is dropped, when:
 *
 * <ul>
 *   <li>fewer than 24 bytes (one header) remain, or
 *   <li>the header is bad and all remaining bytes are zero (space that a crash left unwritten), or
 *   <li>the header is good and the frame ends past the end of the file, or
 *   <li>the header is good, the payload checksum fails, and the frame ends exactly at the end of
 *       the file.
 * </ul>
 *
 * <p>With {@link Recovery#TORN_TAIL}, every other bad frame throws {@link WalCorruptedException}: a
 * bad header followed by data, a bad payload followed by more data, a length above 64 MiB, an
 * operation count below 1, or a sequence number that does not increase. With {@link
 * Recovery#POINT_IN_TIME}, replay stops before the first bad frame of any kind, and the rest of the
 * file is dropped (RocksDB {@code kPointInTimeRecovery}).
 *
 * <p>This class is thread-safe. Do not replay a file while a {@link WalWriter} appends to it.
 */
public final class WalReader {

  /** What replay does with a bad frame that is not a torn last frame. */
  public enum Recovery {
    /**
     * Throw. Use it when every frame was forced before it was acknowledged, so that a bad frame
     * before the end means corrupt data.
     */
    TORN_TAIL,
    /**
     * Stop before it and drop the rest of the file. Use it for the tail that was written after the
     * last {@code force}: a crash can leave any of those pages unwritten, in any order.
     */
    POINT_IN_TIME
  }

  /** Receives each good frame, in file order. */
  @FunctionalInterface
  public interface FrameVisitor {
    /**
     * Called for one frame.
     *
     * @param firstSequence sequence number of the first operation
     * @param operationCount number of operations, at least 1
     * @param payload the frame payload; the visitor may keep it
     */
    void accept(long firstSequence, int operationCount, byte[] payload) throws IOException;
  }

  /**
   * Result of one replay.
   *
   * @param frames good frames visited
   * @param lastSequence highest sequence number visited, or {@code afterSequence} when no frame was
   *     visited
   * @param validBytes length of the good prefix of the file
   * @param droppedBytes bytes after the good prefix: the torn last frame, or with {@link
   *     Recovery#POINT_IN_TIME} everything from the first bad frame (0 when the file ends cleanly)
   */
  public record Result(int frames, long lastSequence, long validBytes, long droppedBytes) {}

  private WalReader() {}

  /** The WAL files in {@code dir}, in sequence order (their names sort in that order). */
  public static List<Path> listFiles(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files
          .filter(p -> {
            String n = p.getFileName().toString();
            return n.startsWith(WalFormat.FILE_PREFIX) && n.endsWith(WalFormat.FILE_SUFFIX);
          })
          .sorted()
          .toList();
    }
  }

  /** Replays {@code file} with {@link Recovery#TORN_TAIL}. */
  public static Result replay(
      Path file, long afterSequence, boolean truncateTornTail, FrameVisitor visitor)
      throws IOException {
    return replay(file, afterSequence, truncateTornTail, Recovery.TORN_TAIL, visitor);
  }

  /**
   * Replays {@code file} and calls {@code visitor} for each good frame.
   *
   * @param afterSequence every frame must start above this sequence number (use 0 for none)
   * @param truncateTornTail when true and bytes are dropped, the file is truncated to its good
   *     prefix and forced, so that a new writer never appends after a bad frame
   * @param recovery what to do with a bad frame that is not a torn last frame
   * @throws WalCorruptedException with {@link Recovery#TORN_TAIL}, if a bad frame is not a torn
   *     last frame
   */
  public static Result replay(
      Path file,
      long afterSequence,
      boolean truncateTornTail,
      Recovery recovery,
      FrameVisitor visitor)
      throws IOException {
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(recovery, "recovery");
    Objects.requireNonNull(visitor, "visitor");
    boolean stopAtBadFrame = recovery == Recovery.POINT_IN_TIME;
    StandardOpenOption mode = truncateTornTail ? StandardOpenOption.WRITE : StandardOpenOption.READ;
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, mode)) {
      long size = channel.size();
      long pos = 0;
      long last = afterSequence;
      int frames = 0;
      byte[] header = new byte[WalFormat.HEADER_BYTES];
      ByteBuffer headerBuf = ByteBuffer.wrap(header).order(WalFormat.ORDER);
      while (pos < size) {
        long remaining = size - pos;
        if (remaining < WalFormat.HEADER_BYTES) {
          break; // torn: incomplete header
        }
        readFully(channel, ByteBuffer.wrap(header), pos);
        int magic = headerBuf.getInt(0);
        int storedHeaderCrc = headerBuf.getInt(WalFormat.HEADER_CRC_OFFSET);
        if (magic != WalFormat.MAGIC
            || storedHeaderCrc != WalFormat.crc32c(header, 0, WalFormat.HEADER_CRC_OFFSET)) {
          if (stopAtBadFrame || allZero(channel, pos, size)) {
            break; // torn: zero-filled space after a crash, or point-in-time stop
          }
          throw new WalCorruptedException(file, pos, "bad header checksum or magic");
        }
        int length = headerBuf.getInt(4);
        long firstSequence = headerBuf.getLong(8);
        int count = headerBuf.getInt(16);
        String bad = null;
        if (length < 0 || length > WalFormat.MAX_PAYLOAD_BYTES) {
          bad = "payload length out of range: " + length;
        } else if (count < 1) {
          bad = "operation count below 1: " + count;
        } else if (firstSequence <= last) {
          bad = "sequence " + firstSequence + " does not increase past " + last;
        }
        if (bad != null) {
          if (stopAtBadFrame) {
            break;
          }
          throw new WalCorruptedException(file, pos, bad);
        }
        long frameEnd = pos + WalFormat.HEADER_BYTES + length + WalFormat.TRAILER_BYTES;
        if (frameEnd > size) {
          break; // torn: payload not fully written
        }
        byte[] payload = new byte[length];
        readFully(channel, ByteBuffer.wrap(payload), pos + WalFormat.HEADER_BYTES);
        ByteBuffer trailer = ByteBuffer.allocate(WalFormat.TRAILER_BYTES).order(WalFormat.ORDER);
        readFully(channel, trailer, pos + WalFormat.HEADER_BYTES + length);
        if (trailer.getInt(0) != WalFormat.crc32c(payload, 0, length)) {
          if (stopAtBadFrame || frameEnd == size) {
            break; // torn: last frame with a partly written payload, or point-in-time stop
          }
          throw new WalCorruptedException(file, pos, "bad payload checksum");
        }
        visitor.accept(firstSequence, count, payload);
        frames++;
        last = firstSequence + count - 1;
        pos = frameEnd;
      }
      long dropped = size - pos;
      if (dropped > 0 && truncateTornTail) {
        channel.truncate(pos);
        channel.force(true);
      }
      return new Result(frames, last, pos, dropped);
    }
  }

  private static void readFully(FileChannel channel, ByteBuffer dst, long position)
      throws IOException {
    long p = position;
    while (dst.hasRemaining()) {
      int n = channel.read(dst, p);
      if (n < 0) {
        throw new EOFException("unexpected end of file at byte " + p);
      }
      p += n;
    }
  }

  private static boolean allZero(FileChannel channel, long from, long size) throws IOException {
    ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
    long p = from;
    while (p < size) {
      buf.clear();
      if (size - p < buf.capacity()) {
        buf.limit((int) (size - p));
      }
      readFully(channel, buf, p);
      for (int i = 0; i < buf.limit(); i++) {
        if (buf.get(i) != 0) {
          return false;
        }
      }
      p += buf.limit();
    }
    return true;
  }
}

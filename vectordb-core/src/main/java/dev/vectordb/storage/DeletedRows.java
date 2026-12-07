package dev.vectordb.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.CRC32C;

/**
 * The deleted rows of one segment, at one generation (ADR-0001, decision 5), as in Lucene's live
 * docs. A new delete creates a new generation with {@link #with}; a written generation file, {@code
 * seg_<id>.del_<gen>}, is never changed. The manifest names the live generation.
 *
 * <p>File layout (little-endian): magic, version, segment ID, generation, rows, deleted count, the
 * bit words, then a footer (magic, algorithm 0 = CRC32C, checksum of all earlier bytes).
 *
 * <p>Instances are immutable and thread-safe.
 */
public final class DeletedRows {

  private static final int MAGIC = 0x314C4544; // "DEL1" in file byte order
  private static final int VERSION = 1;
  private static final int HEADER_BYTES = 32;
  private static final int FOOTER_BYTES = 16;

  private final int rows;
  private final long[] words;
  private final int count;

  private DeletedRows(int rows, long[] words, int count) {
    this.rows = rows;
    this.words = words;
    this.count = count;
  }

  /** No deleted rows, for a segment of {@code rows} rows. */
  public static DeletedRows none(int rows) {
    return new DeletedRows(rows, new long[(rows + 63) / 64], 0);
  }

  /** File name of generation {@code gen} for segment {@code segmentId}. */
  public static String fileName(long segmentId, long gen) {
    return "seg_" + segmentId + ".del_" + gen;
  }

  /** True when {@code row} is deleted. */
  public boolean isDeleted(int row) {
    return (words[row >>> 6] & (1L << row)) != 0;
  }

  /** Number of deleted rows. */
  public int count() {
    return count;
  }

  /** Number of rows in the segment. */
  public int rows() {
    return rows;
  }

  /** A copy with {@code toDelete} rows also deleted. This instance does not change. */
  public DeletedRows with(int[] toDelete) {
    long[] w = words.clone();
    int c = count;
    for (int row : toDelete) {
      if (row < 0 || row >= rows) {
        throw new IllegalArgumentException("row " + row + " outside 0.." + (rows - 1));
      }
      long bit = 1L << row;
      if ((w[row >>> 6] & bit) == 0) {
        w[row >>> 6] |= bit;
        c++;
      }
    }
    return new DeletedRows(rows, w, c);
  }

  /** Writes this generation to {@code dir} and forces the file. The caller forces the directory. */
  public Path write(Path dir, long segmentId, long gen) throws IOException {
    Path file = dir.resolve(fileName(segmentId, gen));
    ByteBuffer buf =
        ByteBuffer.allocate(HEADER_BYTES + 8 * words.length + FOOTER_BYTES)
            .order(SegmentFormat.ORDER);
    buf.putInt(MAGIC).putInt(VERSION).putLong(segmentId).putLong(gen).putInt(rows).putInt(count);
    for (long word : words) {
      buf.putLong(word);
    }
    buf.putInt(~MAGIC).putInt(0);
    CRC32C crc = new CRC32C();
    crc.update(buf.array(), 0, buf.position());
    buf.putLong(crc.getValue());
    buf.flip();
    try (FileChannel ch =
        FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      while (buf.hasRemaining()) {
        ch.write(buf);
      }
      ch.force(true);
    }
    return file;
  }

  /**
   * Reads and checks generation {@code gen} of segment {@code segmentId}.
   *
   * @throws CorruptFileException if a field or the checksum is wrong
   */
  public static DeletedRows read(Path dir, long segmentId, long gen, int rows) throws IOException {
    Path file = dir.resolve(fileName(segmentId, gen));
    byte[] bytes = Files.readAllBytes(file);
    int nWords = (rows + 63) / 64;
    if (bytes.length != HEADER_BYTES + 8 * nWords + FOOTER_BYTES) {
      throw new CorruptFileException(file, "length " + bytes.length + " does not match " + rows);
    }
    ByteBuffer buf = ByteBuffer.wrap(bytes).order(SegmentFormat.ORDER);
    int footer = bytes.length - FOOTER_BYTES;
    CRC32C crc = new CRC32C();
    crc.update(bytes, 0, footer + 8);
    if (buf.getInt(footer) != ~MAGIC || crc.getValue() != buf.getLong(footer + 8)) {
      throw new CorruptFileException(file, "bad footer or checksum");
    }
    if (buf.getInt(0) != MAGIC
        || buf.getInt(4) != VERSION
        || buf.getLong(8) != segmentId
        || buf.getLong(16) != gen
        || buf.getInt(24) != rows) {
      throw new CorruptFileException(file, "header does not match the manifest");
    }
    long[] words = new long[nWords];
    buf.position(HEADER_BYTES);
    buf.asLongBuffer().get(words);
    int count = 0;
    for (long word : words) {
      count += Long.bitCount(word);
    }
    if (count != buf.getInt(28)) {
      throw new CorruptFileException(file, "deleted count does not match the bits");
    }
    return new DeletedRows(rows, words, count);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof DeletedRows d && d.rows == rows && Arrays.equals(d.words, words);
  }

  @Override
  public int hashCode() {
    return 31 * rows + Arrays.hashCode(words);
  }
}

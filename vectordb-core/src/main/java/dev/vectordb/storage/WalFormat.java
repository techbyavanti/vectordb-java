package dev.vectordb.storage;

import java.nio.ByteOrder;
import java.util.zip.CRC32C;

/**
 * Binary layout of a write-ahead log frame (ADR-0001, decision 1). All integers are little-endian.
 *
 * <pre>
 * offset  size  field
 *   0      4    magic            0x314C4157 ("WAL1" in file byte order)
 *   4      4    payload length   0 to MAX_PAYLOAD_BYTES
 *   8      8    first sequence   sequence number of the first operation in the payload
 *  16      4    operation count  1 or more; operations use first to first + count - 1
 *  20      4    header CRC32C    over bytes 0 to 19
 *  24      n    payload
 *  24+n    4    payload CRC32C   over the payload
 * </pre>
 *
 * <p>The header has its own checksum so that a corrupt length is detected. Without it, a corrupt
 * length in a frame in the middle of the file could make that frame look like a torn last frame.
 */
final class WalFormat {

  static final int MAGIC = 0x314C4157;
  static final int HEADER_BYTES = 24;
  static final int HEADER_CRC_OFFSET = 20;
  static final int TRAILER_BYTES = 4;
  static final int MAX_PAYLOAD_BYTES = 64 * 1024 * 1024;
  static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;
  static final String FILE_PREFIX = "wal_";
  static final String FILE_SUFFIX = ".log";

  private WalFormat() {}

  /** File name for the WAL file whose first frame starts at {@code firstSequence}. */
  static String fileName(long firstSequence) {
    return FILE_PREFIX + String.format("%020d", firstSequence) + FILE_SUFFIX;
  }

  static int crc32c(byte[] bytes, int offset, int length) {
    CRC32C crc = new CRC32C();
    crc.update(bytes, offset, length);
    return (int) crc.getValue();
  }
}

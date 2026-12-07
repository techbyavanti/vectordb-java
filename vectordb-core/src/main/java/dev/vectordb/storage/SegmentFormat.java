package dev.vectordb.storage;

import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/**
 * Layout of a segment file, {@code seg_<id>.seg} (ADR-0001, decision 4). All integers and floats
 * are little-endian.
 *
 * <pre>
 * offset            content
 * 0                 header: magic, version, segment id, dim, rows, section offsets
 * 4096              vectors   float32[rows * dim]   (aligned to 4096 bytes, as in Lucene)
 * normsOffset       norms     float32[rows]         squared L2 norm of each vector
 * seqsOffset        seqs      int64[rows]           sequence number of each row (8-byte aligned)
 * idIndexOffset     int32[rows + 1]                 byte offsets into the ID bytes
 * idBytesOffset     UTF-8 record IDs
 * metaIndexOffset   int64[rows + 1]                 byte offsets into the metadata bytes
 * metaBytesOffset   metadata, {@link MetadataCodec} encoding
 * footerOffset      footer: magic, algorithm (0 = CRC32C), checksum
 * </pre>
 *
 * <p>The footer checksum covers every byte before the checksum field, as in Lucene's {@code
 * CodecUtil} footer.
 */
final class SegmentFormat {

  static final int MAGIC = 0x31474553; // "SEG1" in file byte order
  static final int FOOTER_MAGIC = ~MAGIC;
  static final int VERSION = 1;
  static final int DATA_ALIGN = 4096;
  static final int FOOTER_BYTES = 16;
  static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;

  static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ORDER);
  static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ORDER);
  static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ORDER);

  // Header field offsets.
  static final int H_MAGIC = 0;
  static final int H_VERSION = 4;
  static final int H_SEGMENT_ID = 8;
  static final int H_DIM = 16;
  static final int H_ROWS = 20;
  static final int H_NORMS = 24;
  static final int H_SEQS = 32;
  static final int H_ID_INDEX = 40;
  static final int H_ID_BYTES = 48;
  static final int H_META_INDEX = 56;
  static final int H_META_BYTES = 64;
  static final int H_FOOTER = 72;
  static final int HEADER_USED = 80;

  private SegmentFormat() {}

  /** File name of segment {@code id}. */
  static String fileName(long id) {
    return "seg_" + id + ".seg";
  }

  static long align(long offset, int alignment) {
    return (offset + alignment - 1) / alignment * alignment;
  }
}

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
 * quantOffset       (int8 only) lo float32[dim], step float32[dim], qnorms float32[rows]
 * codesOffset       (int8 only) codes uint8[rows * dim]   (aligned to 64 bytes)
 * graphOffset       (HNSW only) graph section, see below (8-byte aligned)
 * ivfOffset         (IVF only) lists int32, centroids float32[lists * dim], starts int32[lists + 1]
 * pqOffset          (PQ only) subspaces int32, centroids int32, codebooks float32[centroids * dim],
 *                   then (aligned to 64 bytes) codes uint8[rows * subspaces]
 * footerOffset      footer: magic, algorithm (0 = CRC32C), checksum
 * </pre>
 *
 * <p>Graph section (ADR-0004, decision 3), int32 values unless noted:
 *
 * <pre>
 * M, maxConn0 (= 2 * M), topLevel, entryNode
 * int64[topLevel + 1]           byte offset of each level
 * level 0:   rows slots of (1 + maxConn0): neighbor count, then neighbors (unused: -1)
 * level L>0: node count n, nodes int32[n] in ascending order, then n slots of (1 + M)
 * </pre>
 *
 * <p>The IVF section (ADR-0004, decision 9) holds the centroid of each list and the first row of
 * each list, with the row count at the end: the rows of the segment are in list order. A segment
 * without lists has 0 in {@code H_IVF}; segments written before this section have 0 there, because
 * the header is zero-filled, so the format version did not change.
 *
 * <p>The PQ section (ADR-0005, decision 8) holds the codebook of each sub-vector ({@link PqCodes})
 * and one byte per sub-vector and row. Like {@code H_IVF}, {@code H_PQ} is 0 in older files.
 *
 * <p>The int8 section (ADR-0005) holds the per-dimension ranges of {@link Int8Quantizer}, the
 * squared norm of each decoded vector (for L2), and the codes. A segment without codes has 0 in
 * both header fields. A segment without a graph has 0 in {@code H_GRAPH}.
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
  static final int H_QUANT = 80;
  static final int H_CODES = 88;
  static final int H_GRAPH = 96;
  static final int H_IVF = 104;
  static final int H_PQ = 112;
  static final int HEADER_USED = 120;
  static final int GRAPH_HEADER_BYTES = 16;
  static final int CODES_ALIGN = 64;

  private SegmentFormat() {}

  /** File name of segment {@code id}. */
  static String fileName(long id) {
    return "seg_" + id + ".seg";
  }

  static long align(long offset, int alignment) {
    return (offset + alignment - 1) / alignment * alignment;
  }
}

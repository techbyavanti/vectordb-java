package dev.vectordb.storage;

import dev.vectordb.index.HnswGraph;
import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/**
 * A read-only, memory-mapped segment file ({@link SegmentFormat}).
 *
 * <p>The file is mapped with the Foreign Function and Memory API ({@link MemorySegment}), as
 * Lucene's {@code MMapDirectory} does, so one mapping can be larger than 2 GiB. Vectors are scored
 * in place; they are not copied to the heap.
 *
 * <p>{@link #open} checks the header, the footer, and the checksum of the whole file.
 *
 * <p>This class is thread-safe for reads. {@link #close} must be called only after the last reader
 * is done (the collection's reference-counted snapshots ensure this). A read after close throws
 * {@link IllegalStateException}; it never reads freed memory.
 */
public final class Segment implements Closeable {

  private static final long CHECKSUM_CHUNK = 1L << 30;

  private final long id;
  private final Arena arena;
  private final MemorySegment data;
  private final int dim;
  private final int rows;
  private final long normsOffset;
  private final long seqsOffset;
  private final long idIndexOffset;
  private final long idBytesOffset;
  private final long metaIndexOffset;
  private final long metaBytesOffset;
  private final long quantOffset;
  private final long codesOffset;
  private final float[] lo;
  private final float[] step;
  private @Nullable HnswGraph graph;

  private Segment(long id, Arena arena, MemorySegment data) {
    this.id = id;
    this.arena = arena;
    this.data = data;
    this.dim = data.get(SegmentFormat.INT, SegmentFormat.H_DIM);
    this.rows = data.get(SegmentFormat.INT, SegmentFormat.H_ROWS);
    this.normsOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_NORMS);
    this.seqsOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_SEQS);
    this.idIndexOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_ID_INDEX);
    this.idBytesOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_ID_BYTES);
    this.metaIndexOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_META_INDEX);
    this.metaBytesOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_META_BYTES);
    this.quantOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_QUANT);
    this.codesOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_CODES);
    if (codesOffset != 0) {
      this.lo = data.asSlice(quantOffset, 4L * dim).toArray(SegmentFormat.FLOAT);
      this.step = data.asSlice(quantOffset + 4L * dim, 4L * dim).toArray(SegmentFormat.FLOAT);
    } else {
      this.lo = new float[0];
      this.step = new float[0];
    }
  }

  /**
   * Maps and checks a segment file.
   *
   * @param expectedId the segment ID the manifest lists for this file
   * @throws CorruptFileException if the header, footer, or checksum is wrong
   */
  // The arena outlives this method: the returned Segment owns it and closes it in close().
  @SuppressWarnings("MustBeClosedChecker")
  public static Segment open(Path file, long expectedId) throws IOException {
    Arena arena = Arena.ofShared();
    try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
      long size = ch.size();
      if (size < SegmentFormat.DATA_ALIGN + SegmentFormat.FOOTER_BYTES) {
        throw new CorruptFileException(file, "file too short: " + size + " bytes");
      }
      MemorySegment data = ch.map(FileChannel.MapMode.READ_ONLY, 0, size, arena);
      check(file, data, expectedId);
      Segment s = new Segment(expectedId, arena, data);
      long graphOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_GRAPH);
      if (graphOffset != 0) {
        long footer = data.get(SegmentFormat.LONG, SegmentFormat.H_FOOTER);
        s.graph = MappedHnswGraph.open(file, data, graphOffset, s.rows, footer);
      }
      return s;
    } catch (IOException | RuntimeException e) {
      arena.close();
      throw e;
    }
  }

  private static void check(Path file, MemorySegment data, long expectedId) throws IOException {
    long size = data.byteSize();
    if (data.get(SegmentFormat.INT, SegmentFormat.H_MAGIC) != SegmentFormat.MAGIC) {
      throw new CorruptFileException(file, "bad magic");
    }
    int version = data.get(SegmentFormat.INT, SegmentFormat.H_VERSION);
    if (version != SegmentFormat.VERSION) {
      throw new CorruptFileException(file, "unsupported version " + version);
    }
    long id = data.get(SegmentFormat.LONG, SegmentFormat.H_SEGMENT_ID);
    if (id != expectedId) {
      throw new CorruptFileException(file, "segment id " + id + ", expected " + expectedId);
    }
    long footer = data.get(SegmentFormat.LONG, SegmentFormat.H_FOOTER);
    if (footer + SegmentFormat.FOOTER_BYTES != size) {
      throw new CorruptFileException(file, "footer offset does not match the file size");
    }
    if (data.get(SegmentFormat.INT, footer) != SegmentFormat.FOOTER_MAGIC
        || data.get(SegmentFormat.INT, footer + 4) != 0) {
      throw new CorruptFileException(file, "bad footer");
    }
    CRC32C crc = new CRC32C();
    long covered = footer + 8;
    for (long pos = 0; pos < covered; pos += CHECKSUM_CHUNK) {
      // A ByteBuffer holds at most 2 GiB, so files larger than that are summed in chunks.
      crc.update(data.asSlice(pos, Math.min(CHECKSUM_CHUNK, covered - pos)).asByteBuffer());
    }
    if (crc.getValue() != data.get(SegmentFormat.LONG, footer + 8)) {
      throw new CorruptFileException(file, "checksum mismatch");
    }
  }

  /** File name of segment {@code id}: {@code seg_<id>.seg}. */
  public static String fileName(long id) {
    return SegmentFormat.fileName(id);
  }

  /** Segment ID. */
  public long id() {
    return id;
  }

  /** Number of rows, including rows deleted later by tombstones. */
  public int rows() {
    return rows;
  }

  /** Vector dimension. */
  public int dim() {
    return dim;
  }

  /** Record ID of {@code row}. */
  public String recordId(int row) {
    long from = data.get(SegmentFormat.INT, idIndexOffset + 4L * row);
    long to = data.get(SegmentFormat.INT, idIndexOffset + 4L * (row + 1));
    byte[] b = data.asSlice(idBytesOffset + from, to - from).toArray(ValueLayout.JAVA_BYTE);
    return new String(b, StandardCharsets.UTF_8);
  }

  /** Sequence number of {@code row}. */
  public long sequence(int row) {
    return data.get(SegmentFormat.LONG, seqsOffset + 8L * row);
  }

  /** Metadata encoding of {@code row} ({@link MetadataCodec}). */
  public byte[] metadataBytes(int row) {
    long from = data.get(SegmentFormat.LONG, metaIndexOffset + 8L * row);
    long to = data.get(SegmentFormat.LONG, metaIndexOffset + 8L * (row + 1));
    return data.asSlice(metaBytesOffset + from, to - from).toArray(ValueLayout.JAVA_BYTE);
  }

  /** The HNSW graph over the rows of this segment, or null when it has none (ADR-0004). */
  public @Nullable HnswGraph graph() {
    return graph;
  }

  /** Score of one row, as {@link #scoreRows} computes it. For graph traversal. */
  public float score(float[] query, float queryNormSq, boolean l2, int row) {
    long off = SegmentFormat.DATA_ALIGN + 4L * row * dim;
    float d = 0f;
    for (int j = 0; j < dim; j++) {
      d += query[j] * data.get(SegmentFormat.FLOAT, off + 4L * j);
    }
    if (!l2) {
      return d;
    }
    float norm = data.get(SegmentFormat.FLOAT, normsOffset + 4L * row);
    return -(norm - 2f * d + queryNormSq);
  }

  /** Copy of the vector of {@code row}. */
  public float[] vector(int row) {
    return data.asSlice(SegmentFormat.DATA_ALIGN + 4L * row * dim, 4L * dim)
        .toArray(SegmentFormat.FLOAT);
  }

  /**
   * Scores {@code count} rows from {@code startRow} against {@code query}. Higher is more similar:
   * the dot product, or for L2 the negative squared distance.
   *
   * @param queryNormSq squared norm of the query (used for L2)
   * @param out receives one score per row
   */
  public void scoreRows(
      float[] query, float queryNormSq, boolean l2, int startRow, int count, float[] out) {
    long base = SegmentFormat.DATA_ALIGN + 4L * startRow * dim;
    for (int i = 0; i < count; i++) {
      float d = 0f;
      long off = base + 4L * i * dim;
      for (int j = 0; j < dim; j++) {
        d += query[j] * data.get(SegmentFormat.FLOAT, off + 4L * j);
      }
      if (l2) {
        float norm = data.get(SegmentFormat.FLOAT, normsOffset + 4L * (startRow + i));
        out[i] = -(norm - 2f * d + queryNormSq);
      } else {
        out[i] = d;
      }
    }
  }

  /** True when the segment has int8 codes (ADR-0005). */
  public boolean hasCodes() {
    return codesOffset != 0;
  }

  /** Bytes of int8 codes that a scan reads: {@code rows * dim}, or 0 without codes. */
  public long codeBytes() {
    return hasCodes() ? (long) rows * dim : 0;
  }

  /**
   * Prepares {@code query} for {@link #scoreRowsInt8}. Decoding is folded into the query: for
   * {@code x_j = lo_j + code_j * step_j}, the dot product is {@code sum(q_j * lo_j) + sum((q_j *
   * step_j) * code_j)}.
   *
   * @return {@code dim} weights {@code q_j * step_j}, then the constant {@code sum(q_j * lo_j)}
   */
  public float[] prepareInt8(float[] query) {
    float[] prepared = new float[dim + 1];
    float constant = 0f;
    for (int j = 0; j < dim; j++) {
      prepared[j] = query[j] * step[j];
      constant += query[j] * lo[j];
    }
    prepared[dim] = constant;
    return prepared;
  }

  /**
   * Scores rows from their int8 codes, like {@link #scoreRows}: the scores of the decoded vectors.
   * Reads {@code dim} bytes per row instead of {@code 4 * dim}.
   *
   * @param prepared the result of {@link #prepareInt8} for the query
   */
  public void scoreRowsInt8(
      float[] prepared, float queryNormSq, boolean l2, int startRow, int count, float[] out) {
    if (!hasCodes()) {
      throw new IllegalStateException("segment " + id + " has no int8 codes");
    }
    long base = codesOffset + (long) startRow * dim;
    long qnorms = quantOffset + 8L * dim;
    float constant = prepared[dim];
    for (int i = 0; i < count; i++) {
      long off = base + (long) i * dim;
      float d = constant;
      for (int j = 0; j < dim; j++) {
        d += prepared[j] * (data.get(ValueLayout.JAVA_BYTE, off + j) & 0xFF);
      }
      if (l2) {
        float norm = data.get(SegmentFormat.FLOAT, qnorms + 4L * (startRow + i));
        out[i] = -(norm - 2f * d + queryNormSq);
      } else {
        out[i] = d;
      }
    }
  }

  /** Unmaps the file. Call only after the last reader is done. */
  @Override
  public void close() {
    arena.close();
  }
}

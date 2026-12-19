package dev.vectordb.storage;

import dev.vectordb.index.HnswGraph;
import dev.vectordb.vectorization.ByteQuery;
import dev.vectordb.vectorization.VectorKernels;
import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/**
 * A read-only, memory-mapped segment file ({@link SegmentFormat}).
 *
 * <p>The file is mapped with the Foreign Function and Memory API ({@link MemorySegment}), as
 * Lucene's {@code MMapDirectory} does, so one mapping can be larger than 2 GiB. Vectors are scored
 * in place; they are not copied to the heap. The inner loops are the segment's {@link
 * VectorKernels} (ADR-0010): float32 dot products, and integer dot products of the int8 codes with
 * an 8-bit query.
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
  private final VectorKernels kernels;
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
  private @Nullable IvfLists ivf;
  private @Nullable PqView pq;

  private Segment(long id, Arena arena, MemorySegment data, VectorKernels kernels) {
    this.id = id;
    this.kernels = kernels;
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
  public static Segment open(Path file, long expectedId) throws IOException {
    return open(file, expectedId, VectorKernels.best());
  }

  /**
   * Maps and checks a segment file, and scores it with {@code kernels} (benchmarks compare them).
   *
   * @param expectedId the segment ID the manifest lists for this file
   * @throws CorruptFileException if the header, footer, or checksum is wrong
   */
  // The arena outlives this method: the returned Segment owns it and closes it in close().
  @SuppressWarnings("MustBeClosedChecker")
  public static Segment open(Path file, long expectedId, VectorKernels kernels) throws IOException {
    Objects.requireNonNull(kernels, "kernels");
    Arena arena = Arena.ofShared();
    try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
      long size = ch.size();
      if (size < SegmentFormat.DATA_ALIGN + SegmentFormat.FOOTER_BYTES) {
        throw new CorruptFileException(file, "file too short: " + size + " bytes");
      }
      MemorySegment data = ch.map(FileChannel.MapMode.READ_ONLY, 0, size, arena);
      check(file, data, expectedId);
      Segment s = new Segment(expectedId, arena, data, kernels);
      long graphOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_GRAPH);
      if (graphOffset != 0) {
        long footer = data.get(SegmentFormat.LONG, SegmentFormat.H_FOOTER);
        s.graph = MappedHnswGraph.open(file, data, graphOffset, s.rows, footer);
      }
      long ivfOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_IVF);
      if (ivfOffset != 0) {
        long footer = data.get(SegmentFormat.LONG, SegmentFormat.H_FOOTER);
        s.ivf = readIvf(file, data, ivfOffset, s.rows, s.dim, footer);
      }
      long pqOffset = data.get(SegmentFormat.LONG, SegmentFormat.H_PQ);
      if (pqOffset != 0) {
        long footer = data.get(SegmentFormat.LONG, SegmentFormat.H_FOOTER);
        s.pq = PqView.read(file, data, pqOffset, s.rows, s.dim, footer);
      }
      return s;
    } catch (IOException | RuntimeException e) {
      arena.close();
      throw e;
    }
  }

  /** Reads the IVF section; the checksum is already checked, so an error here is a writer bug. */
  private static IvfLists readIvf(
      Path file, MemorySegment data, long offset, int rows, int dim, long footer)
      throws CorruptFileException {
    if (offset < SegmentFormat.DATA_ALIGN || offset + 4 > footer) {
      throw new CorruptFileException(file, "IVF section outside the file");
    }
    int lists = data.get(SegmentFormat.INT, offset);
    long centroidBytes = 4L * lists * dim;
    if (lists < 1 || offset + 4 + centroidBytes + 4L * (lists + 1) > footer) {
      throw new CorruptFileException(file, "IVF section size does not match the file");
    }
    float[] centroids = data.asSlice(offset + 4, centroidBytes).toArray(SegmentFormat.FLOAT);
    int[] starts =
        data.asSlice(offset + 4 + centroidBytes, 4L * (lists + 1)).toArray(SegmentFormat.INT);
    try {
      IvfLists ivf = new IvfLists(dim, centroids, starts);
      if (ivf.rows() != rows) {
        throw new CorruptFileException(
            file, "IVF lists cover " + ivf.rows() + " rows, not " + rows);
      }
      return ivf;
    } catch (IllegalArgumentException e) {
      throw new CorruptFileException(file, "bad IVF lists: " + e.getMessage());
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

  /** The IVF lists of this segment, or null when it has none (ADR-0004 decision 9). */
  public @Nullable IvfLists ivf() {
    return ivf;
  }

  /** Score of one row, as {@link #scoreRows} computes it. For graph traversal. */
  public float score(float[] query, float queryNormSq, boolean l2, int row) {
    float d = kernels.dot(query, data, SegmentFormat.DATA_ALIGN + 4L * row * dim, dim);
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
      float d = kernels.dot(query, data, base + 4L * i * dim, dim);
      if (l2) {
        float norm = data.get(SegmentFormat.FLOAT, normsOffset + 4L * (startRow + i));
        out[i] = -(norm - 2f * d + queryNormSq);
      } else {
        out[i] = d;
      }
    }
  }

  /** True when the segment has compressed codes: int8 or PQ (ADR-0005). */
  public boolean hasCodes() {
    return codesOffset != 0 || pq != null;
  }

  /** True when the segment has PQ codes (ADR-0005 decision 8). */
  public boolean hasPqCodes() {
    return pq != null;
  }

  /**
   * Bytes of codes that a scan reads: {@code rows * dim} for int8, {@code rows * subspaces} for PQ,
   * or 0 without codes.
   */
  public long codeBytes() {
    PqView p = pq;
    if (p != null) {
      return (long) rows * p.subspaces();
    }
    return codesOffset != 0 ? (long) rows * dim : 0;
  }

  /**
   * A scan of the codes of this segment for {@code query}, or null when the segment has no codes.
   * PQ codes come first when a segment has both.
   *
   * @param queryNormSq squared norm of the query (used for L2)
   */
  public @Nullable CodeScan codeScan(float[] query, float queryNormSq, boolean l2) {
    PqView p = pq;
    if (p != null) {
      return p.scan(data, query, l2);
    }
    if (codesOffset == 0) {
      return null;
    }
    Int8Query prepared = prepareInt8(query);
    return (start, count, out) -> scoreRowsInt8(prepared, queryNormSq, l2, start, count, out);
  }

  /**
   * Prepares {@code query} for {@link #scoreRowsInt8} (ADR-0005, ADR-0010). Decoding is folded into
   * the query: for {@code x_j = lo_j + code_j * step_j}, the dot product is {@code sum(q_j * lo_j)
   * + sum((q_j * step_j) * code_j)}. The weights {@code q_j * step_j} are then quantized to signed
   * bytes with one scale, so that the scan multiplies integers, as Lucene and Qdrant quantize the
   * query.
   */
  public Int8Query prepareInt8(float[] query) {
    float[] weights = new float[dim];
    float constant = 0f;
    for (int j = 0; j < dim; j++) {
      weights[j] = query[j] * step[j];
      constant += query[j] * lo[j];
    }
    return Int8Query.quantize(weights, constant);
  }

  /**
   * Scores rows from their int8 codes, like {@link #scoreRows}: the scores of the decoded vectors,
   * with the query rounded to 8 bits ({@link Int8Query#maxError}). Reads {@code dim} bytes per row
   * instead of {@code 4 * dim}.
   *
   * @param prepared the result of {@link #prepareInt8} for the query
   */
  public void scoreRowsInt8(
      Int8Query prepared, float queryNormSq, boolean l2, int startRow, int count, float[] out) {
    if (codesOffset == 0) {
      throw new IllegalStateException("segment " + id + " has no int8 codes");
    }
    long base = codesOffset + (long) startRow * dim;
    long qnorms = quantOffset + 8L * dim;
    ByteQuery weights = prepared.weights();
    float scale = prepared.scale();
    float constant = prepared.constant();
    for (int i = 0; i < count; i++) {
      float d = constant + scale * kernels.dotUint8(weights, data, base + (long) i * dim);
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

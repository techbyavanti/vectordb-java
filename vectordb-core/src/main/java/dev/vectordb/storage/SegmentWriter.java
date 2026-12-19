package dev.vectordb.storage;

import dev.vectordb.index.OnHeapHnswGraph;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/**
 * Writes one immutable segment file ({@link SegmentFormat}). The file is forced before {@link
 * #write} returns. The caller forces the directory and then commits the manifest; until then the
 * file is not part of the collection, and recovery deletes it.
 *
 * <p>This class is thread-safe (it has no state).
 */
public final class SegmentWriter {

  private static final int BUFFER_BYTES = 1 << 20;

  private SegmentWriter() {}

  /**
   * Writes a segment.
   *
   * @param vectors row-major, {@code rows * dim} values, already normalized for cosine
   * @param ids one record ID per row
   * @param seqs one sequence number per row
   * @param metadata one {@link MetadataCodec} encoding per row
   * @throws java.nio.file.FileAlreadyExistsException if the file exists
   * @throws IllegalArgumentException if the array lengths do not match {@code rows} and {@code dim}
   */
  public static void write(
      Path file,
      long segmentId,
      int dim,
      int rows,
      float[] vectors,
      String[] ids,
      long[] seqs,
      byte[][] metadata)
      throws IOException {
    write(file, segmentId, dim, rows, vectors, ids, seqs, metadata, false);
  }

  /**
   * Writes a segment, with int8 codes when {@code int8} is true ({@link Int8Quantizer}). The
   * float32 vectors are always written, for rerank.
   */
  public static void write(
      Path file,
      long segmentId,
      int dim,
      int rows,
      float[] vectors,
      String[] ids,
      long[] seqs,
      byte[][] metadata,
      boolean int8)
      throws IOException {
    write(file, segmentId, dim, rows, vectors, ids, seqs, metadata, int8, null);
  }

  /**
   * Writes a segment with optional int8 codes and an optional HNSW graph over its rows (ADR-0004).
   *
   * @param graph a graph over exactly {@code rows} nodes, or null for none
   */
  public static void write(
      Path file,
      long segmentId,
      int dim,
      int rows,
      float[] vectors,
      String[] ids,
      long[] seqs,
      byte[][] metadata,
      boolean int8,
      @Nullable OnHeapHnswGraph graph)
      throws IOException {
    write(file, segmentId, dim, rows, vectors, ids, seqs, metadata, int8, graph, null);
  }

  /**
   * Writes a segment with optional int8 codes, an optional HNSW graph, and optional IVF lists
   * (ADR-0004). The rows must already be in list order.
   *
   * @param graph a graph over exactly {@code rows} nodes, or null for none
   * @param ivf lists over exactly {@code rows} rows with dimension {@code dim}, or null for none
   */
  public static void write(
      Path file,
      long segmentId,
      int dim,
      int rows,
      float[] vectors,
      String[] ids,
      long[] seqs,
      byte[][] metadata,
      boolean int8,
      @Nullable OnHeapHnswGraph graph,
      @Nullable IvfLists ivf)
      throws IOException {
    write(
        file,
        segmentId,
        new SegmentRows(dim, rows, vectors, ids, seqs, metadata),
        new SegmentSections(int8, graph, ivf, null));
  }

  /**
   * Writes a segment with the optional sections in {@code sections}: int8 codes, an HNSW graph, IVF
   * lists (the rows must already be in list order), and PQ codes of the rows.
   *
   * @throws IllegalArgumentException if a section does not match the rows and dimension
   */
  public static void write(Path file, long segmentId, SegmentRows data, SegmentSections sections)
      throws IOException {
    Objects.requireNonNull(file, "file");
    int dim = data.dim();
    int rows = data.rows();
    float[] vectors = data.vectors();
    String[] ids = data.ids();
    long[] seqs = data.seqs();
    byte[][] metadata = data.metadata();
    boolean int8 = sections.int8();
    OnHeapHnswGraph graph = sections.graph();
    IvfLists ivf = sections.ivf();
    PqCodes pq = sections.pq();
    if (pq != null && (pq.rows() != rows || pq.dim() != dim)) {
      throw new IllegalArgumentException("PQ codes do not match the rows and dimension");
    }
    if (graph != null && graph.size() != rows) {
      throw new IllegalArgumentException("graph has " + graph.size() + " nodes, not " + rows);
    }
    if (ivf != null && (ivf.rows() != rows || ivf.dim() != dim)) {
      throw new IllegalArgumentException("IVF lists do not match the rows and dimension");
    }
    if (dim < 1 || rows < 0) {
      throw new IllegalArgumentException("dim must be >= 1 and rows >= 0");
    }
    if ((long) rows * dim > vectors.length
        || ids.length < rows
        || seqs.length < rows
        || metadata.length < rows) {
      throw new IllegalArgumentException("arrays shorter than rows = " + rows);
    }
    byte[][] idBytes = new byte[rows][];
    long idTotal = 0;
    long metaTotal = 0;
    for (int r = 0; r < rows; r++) {
      idBytes[r] = ids[r].getBytes(StandardCharsets.UTF_8);
      idTotal += idBytes[r].length;
      metaTotal += metadata[r].length;
    }
    long vectorsOffset = SegmentFormat.DATA_ALIGN;
    long normsOffset = vectorsOffset + 4L * rows * dim;
    long seqsOffset = SegmentFormat.align(normsOffset + 4L * rows, 8);
    long idIndexOffset = seqsOffset + 8L * rows;
    long idBytesOffset = idIndexOffset + 4L * (rows + 1);
    long metaIndexOffset = SegmentFormat.align(idBytesOffset + idTotal, 8);
    long metaBytesOffset = metaIndexOffset + 8L * (rows + 1);
    long quantOffset = 0;
    long codesOffset = 0;
    long footerOffset = metaBytesOffset + metaTotal;
    Int8Quantizer.Params quant = null;
    if (int8) {
      quant = Int8Quantizer.train(vectors, rows, dim);
      quantOffset = SegmentFormat.align(footerOffset, 8);
      codesOffset =
          SegmentFormat.align(quantOffset + 4L * (2L * dim + rows), SegmentFormat.CODES_ALIGN);
      footerOffset = codesOffset + (long) rows * dim;
    }
    long graphOffset = 0;
    int[][] levelNodes = new int[0][];
    if (graph != null && rows > 0) {
      graphOffset = SegmentFormat.align(footerOffset, 8);
      levelNodes = new int[graph.topLevel() + 1][];
      for (int level = 1; level <= graph.topLevel(); level++) {
        levelNodes[level] = graph.nodesOnLevel(level);
      }
      footerOffset = graphOffset + graphBytes(graph, rows, levelNodes);
    }
    long ivfOffset = 0;
    if (ivf != null && rows > 0) {
      ivfOffset = SegmentFormat.align(footerOffset, 8);
      footerOffset = ivfOffset + ivf.sectionBytes();
    }
    long pqOffset = 0;
    long pqCodesOffset = 0;
    if (pq != null && rows > 0) {
      pqOffset = SegmentFormat.align(footerOffset, 8);
      pqCodesOffset = SegmentFormat.align(pqOffset + pq.codebookBytes(), SegmentFormat.CODES_ALIGN);
      footerOffset = pqCodesOffset + (long) rows * pq.subspaces();
    }
    if (idTotal > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("record IDs exceed 2 GiB in one segment");
    }

    try (FileChannel ch =
            FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        Out out = new Out(ch)) {
      ByteBuffer header = ByteBuffer.allocate(SegmentFormat.DATA_ALIGN).order(SegmentFormat.ORDER);
      header.putInt(SegmentFormat.H_MAGIC, SegmentFormat.MAGIC);
      header.putInt(SegmentFormat.H_VERSION, SegmentFormat.VERSION);
      header.putLong(SegmentFormat.H_SEGMENT_ID, segmentId);
      header.putInt(SegmentFormat.H_DIM, dim);
      header.putInt(SegmentFormat.H_ROWS, rows);
      header.putLong(SegmentFormat.H_NORMS, normsOffset);
      header.putLong(SegmentFormat.H_SEQS, seqsOffset);
      header.putLong(SegmentFormat.H_ID_INDEX, idIndexOffset);
      header.putLong(SegmentFormat.H_ID_BYTES, idBytesOffset);
      header.putLong(SegmentFormat.H_META_INDEX, metaIndexOffset);
      header.putLong(SegmentFormat.H_META_BYTES, metaBytesOffset);
      header.putLong(SegmentFormat.H_FOOTER, footerOffset);
      header.putLong(SegmentFormat.H_QUANT, quantOffset);
      header.putLong(SegmentFormat.H_CODES, codesOffset);
      header.putLong(SegmentFormat.H_GRAPH, graphOffset);
      header.putLong(SegmentFormat.H_IVF, ivfOffset);
      header.putLong(SegmentFormat.H_PQ, pqOffset);
      out.put(header.array());

      long n = (long) rows * dim;
      for (long i = 0; i < n; i++) {
        out.putFloat(vectors[(int) i]);
      }
      for (int r = 0; r < rows; r++) {
        double s = 0;
        int base = r * dim;
        for (int j = 0; j < dim; j++) {
          float x = vectors[base + j];
          s += (double) x * x;
        }
        out.putFloat((float) s);
      }
      out.padTo(seqsOffset);
      for (int r = 0; r < rows; r++) {
        out.putLong(seqs[r]);
      }
      int idPos = 0;
      out.putInt(0);
      for (int r = 0; r < rows; r++) {
        idPos += idBytes[r].length;
        out.putInt(idPos);
      }
      for (int r = 0; r < rows; r++) {
        out.put(idBytes[r]);
      }
      out.padTo(metaIndexOffset);
      long metaPos = 0;
      out.putLong(0);
      for (int r = 0; r < rows; r++) {
        metaPos += metadata[r].length;
        out.putLong(metaPos);
      }
      for (int r = 0; r < rows; r++) {
        out.put(metadata[r]);
      }
      if (quant != null) {
        writeInt8(out, quant, vectors, rows, dim, quantOffset, codesOffset);
      }
      if (graphOffset != 0) {
        writeGraph(out, Objects.requireNonNull(graph), rows, levelNodes, graphOffset);
      }
      if (ivfOffset != 0) {
        writeIvf(out, Objects.requireNonNull(ivf), ivfOffset);
      }
      if (pqOffset != 0) {
        writePq(out, Objects.requireNonNull(pq), pqOffset, pqCodesOffset);
      }
      if (out.position() != footerOffset) {
        throw new IllegalStateException("layout error: " + out.position() + " != " + footerOffset);
      }
      out.putInt(SegmentFormat.FOOTER_MAGIC);
      out.putInt(0); // algorithm: CRC32C
      out.putChecksum();
      out.flush();
      ch.force(true);
    }
  }

  private static void writeInt8(
      Out out,
      Int8Quantizer.Params quant,
      float[] vectors,
      int rows,
      int dim,
      long quantOffset,
      long codesOffset)
      throws IOException {
    out.padTo(quantOffset);
    for (int j = 0; j < dim; j++) {
      out.putFloat(quant.lo()[j]);
    }
    for (int j = 0; j < dim; j++) {
      out.putFloat(quant.step()[j]);
    }
    // Encode each value one time: the norms come first in the file, but need the codes.
    byte[] codes = new byte[rows * dim]; // a quarter of the size of the float32 vectors
    for (int r = 0; r < rows; r++) {
      double s = 0;
      for (int j = 0; j < dim; j++) {
        int code = Int8Quantizer.encode(vectors[r * dim + j], quant, j);
        codes[r * dim + j] = (byte) code;
        double x = Int8Quantizer.decode(code, quant, j);
        s += x * x;
      }
      out.putFloat((float) s); // squared norm of the decoded vector, for L2
    }
    out.padTo(codesOffset);
    for (byte code : codes) {
      out.putByte(code);
    }
  }

  private static void writeIvf(Out out, IvfLists ivf, long ivfOffset) throws IOException {
    out.padTo(ivfOffset);
    out.putInt(ivf.lists());
    for (float x : ivf.centroids()) {
      out.putFloat(x);
    }
    for (int start : ivf.starts()) {
      out.putInt(start);
    }
  }

  private static void writePq(Out out, PqCodes pq, long pqOffset, long codesOffset)
      throws IOException {
    out.padTo(pqOffset);
    out.putInt(pq.subspaces());
    out.putInt(pq.centroids());
    for (float x : pq.codebookData()) {
      out.putFloat(x);
    }
    out.padTo(codesOffset);
    out.put(pq.codeData());
  }

  private static long graphBytes(OnHeapHnswGraph g, int rows, int[][] levelNodes) {
    int m = g.maxConnections();
    long bytes = SegmentFormat.GRAPH_HEADER_BYTES + 8L * (g.topLevel() + 1);
    bytes += 4L * (1 + 2 * m) * rows;
    for (int level = 1; level <= g.topLevel(); level++) {
      int n = levelNodes[level].length;
      bytes += 4 + 4L * n + 4L * (1 + m) * n;
    }
    return bytes;
  }

  private static void writeGraph(
      Out out, OnHeapHnswGraph g, int rows, int[][] levelNodes, long graphOffset)
      throws IOException {
    int m = g.maxConnections();
    out.padTo(graphOffset);
    out.putInt(m);
    out.putInt(2 * m);
    out.putInt(g.topLevel());
    out.putInt(g.entryNode());
    long pos = graphOffset + SegmentFormat.GRAPH_HEADER_BYTES + 8L * (g.topLevel() + 1);
    out.putLong(pos);
    pos += 4L * (1 + 2 * m) * rows;
    for (int level = 1; level <= g.topLevel(); level++) {
      out.putLong(pos);
      int n = levelNodes[level].length;
      pos += 4 + 4L * n + 4L * (1 + m) * n;
    }
    int[] buf = new int[2 * m];
    for (int node = 0; node < rows; node++) {
      writeSlot(out, buf, g.neighbors(0, node, buf), 2 * m);
    }
    for (int level = 1; level <= g.topLevel(); level++) {
      out.putInt(levelNodes[level].length);
      for (int node : levelNodes[level]) {
        out.putInt(node);
      }
      for (int node : levelNodes[level]) {
        writeSlot(out, buf, g.neighbors(level, node, buf), m);
      }
    }
  }

  private static void writeSlot(Out out, int[] neighbors, int n, int width) throws IOException {
    out.putInt(n);
    for (int i = 0; i < width; i++) {
      out.putInt(i < n ? neighbors[i] : -1);
    }
  }

  /** Buffered little-endian output that tracks a CRC32C of everything written. */
  private static final class Out implements AutoCloseable {
    private final FileChannel ch;
    private final ByteBuffer buf = ByteBuffer.allocate(BUFFER_BYTES).order(SegmentFormat.ORDER);
    private final CRC32C crc = new CRC32C();
    private long position;

    Out(FileChannel ch) {
      this.ch = ch;
    }

    long position() {
      return position;
    }

    void ensure(int bytes) throws IOException {
      if (buf.remaining() < bytes) {
        flush();
      }
    }

    void putFloat(float v) throws IOException {
      ensure(4);
      buf.putFloat(v);
      position += 4;
    }

    void putInt(int v) throws IOException {
      ensure(4);
      buf.putInt(v);
      position += 4;
    }

    void putByte(byte v) throws IOException {
      ensure(1);
      buf.put(v);
      position++;
    }

    void putLong(long v) throws IOException {
      ensure(8);
      buf.putLong(v);
      position += 8;
    }

    void put(byte[] b) throws IOException {
      int off = 0;
      while (off < b.length) {
        ensure(1);
        int n = Math.min(buf.remaining(), b.length - off);
        buf.put(b, off, n);
        off += n;
        position += n;
      }
    }

    void padTo(long offset) throws IOException {
      while (position < offset) {
        ensure(1);
        buf.put((byte) 0);
        position++;
      }
    }

    /** Writes the CRC32C of every byte written so far, as an 8-byte value. */
    void putChecksum() throws IOException {
      flush();
      putLong(crc.getValue());
    }

    void flush() throws IOException {
      buf.flip();
      crc.update(buf.duplicate());
      while (buf.hasRemaining()) {
        ch.write(buf);
      }
      buf.clear();
    }

    @Override
    public void close() throws IOException {
      flush();
    }
  }
}

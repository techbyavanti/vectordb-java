package dev.vectordb.storage;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;

/**
 * The PQ section of a mapped segment (ADR-0005 decision 8). The codebooks are copied to the heap at
 * open (256 centroids of {@code dim} values: 128 KiB at 128 dimensions); the codes stay in the
 * mapped file. Immutable and thread-safe.
 */
final class PqView {

  /** Rows whose codes one scan copies from the mapped file at a time. */
  private static final int BLOCK_ROWS = 256;

  private final int dim;
  private final int subspaces;
  private final int centroids;
  private final float[] codebooks;
  private final int[] offsets; // subspaces + 1 dimension offsets
  private final long codesOffset;

  private PqView(int dim, int subspaces, int centroids, float[] codebooks, long codesOffset) {
    this.dim = dim;
    this.subspaces = subspaces;
    this.centroids = centroids;
    this.codebooks = codebooks;
    this.codesOffset = codesOffset;
    this.offsets = new int[subspaces + 1];
    for (int m = 0; m <= subspaces; m++) {
      offsets[m] = PqCodes.offset(m, dim, subspaces);
    }
  }

  /** Reads the section; the checksum is already checked, so an error here is a writer bug. */
  static PqView read(Path file, MemorySegment data, long offset, int rows, int dim, long footer)
      throws CorruptFileException {
    if (offset < SegmentFormat.DATA_ALIGN || offset + 8 > footer) {
      throw new CorruptFileException(file, "PQ section outside the file");
    }
    int subspaces = data.get(SegmentFormat.INT, offset);
    int centroids = data.get(SegmentFormat.INT, offset + 4);
    if (subspaces < 1 || subspaces > dim || centroids < 1 || centroids > PqCodes.MAX_CENTROIDS) {
      throw new CorruptFileException(file, "bad PQ header");
    }
    long bookBytes = 4L * centroids * dim;
    long codes = SegmentFormat.align(offset + 8 + bookBytes, SegmentFormat.CODES_ALIGN);
    if (codes + (long) rows * subspaces != footer) {
      throw new CorruptFileException(file, "PQ section size does not match the file");
    }
    float[] books = data.asSlice(offset + 8, bookBytes).toArray(SegmentFormat.FLOAT);
    return new PqView(dim, subspaces, centroids, books, codes);
  }

  int subspaces() {
    return subspaces;
  }

  /**
   * A scan for {@code query}: one table of {@code subspaces * centroids} partial scores, then one
   * table lookup per sub-vector and row (asymmetric distance computation, as FAISS {@code
   * IndexPQ}). For L2 the partial scores are negative squared distances, so their sum is the
   * negative squared distance to the decoded vector; else they are dot products.
   */
  CodeScan scan(MemorySegment data, float[] query, boolean l2) {
    float[] table = new float[subspaces * centroids];
    for (int m = 0; m < subspaces; m++) {
      int from = offsets[m];
      int size = offsets[m + 1] - from;
      int book = centroids * from;
      for (int c = 0; c < centroids; c++) {
        int centroid = book + c * size;
        float s = 0f;
        for (int j = 0; j < size; j++) {
          float x = codebooks[centroid + j];
          float q = query[from + j];
          s += l2 ? -(q - x) * (q - x) : q * x;
        }
        table[m * centroids + c] = s;
      }
    }
    return new Scan(data, table);
  }

  /** Table lookups over blocks of codes copied from the mapped file. */
  private final class Scan implements CodeScan {
    private final MemorySegment data;
    private final float[] table;
    private final byte[] block = new byte[BLOCK_ROWS * subspaces];

    Scan(MemorySegment data, float[] table) {
      this.data = data;
      this.table = table;
    }

    @Override
    public void scoreRows(int startRow, int count, float[] out) {
      for (int done = 0; done < count; done += BLOCK_ROWS) {
        int n = Math.min(BLOCK_ROWS, count - done);
        long from = codesOffset + (long) (startRow + done) * subspaces;
        MemorySegment.copy(data, ValueLayout.JAVA_BYTE, from, block, 0, n * subspaces);
        for (int i = 0; i < n; i++) {
          int base = i * subspaces;
          float s = 0f;
          for (int m = 0; m < subspaces; m++) {
            s += table[m * centroids + Byte.toUnsignedInt(block[base + m])];
          }
          out[done + i] = s;
        }
      }
    }
  }

  @Override
  public String toString() {
    return "PqView[dim=" + dim + ", subspaces=" + subspaces + ", centroids=" + centroids + "]";
  }
}

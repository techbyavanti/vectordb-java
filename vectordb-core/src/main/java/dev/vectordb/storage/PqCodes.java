package dev.vectordb.storage;

import java.util.Objects;

/**
 * Product-quantization codes of one segment (ADR-0005 decision 8): the vector is split into {@code
 * subspaces} sub-vectors, each sub-vector has a codebook of {@code centroids} centroids (at most
 * 256), and each row stores one byte per sub-vector, the index of its nearest centroid.
 *
 * <p>Sub-vector {@code m} covers dimensions {@link #offset offset(m)} to {@code offset(m + 1)}, so
 * the sizes differ by at most one when the dimension is not a multiple of the sub-vector count. The
 * codebook of sub-vector {@code m} starts at {@code centroids * offset(m)} in {@link #codebooks}
 * and holds {@code centroids} rows of {@code size(m)} values.
 *
 * <p>Immutable after construction; the arrays are copied in and out, so instances are thread-safe.
 */
public final class PqCodes {

  /** Most centroids per sub-vector: the code of a sub-vector is one byte. */
  public static final int MAX_CENTROIDS = 256;

  private final int dim;
  private final int subspaces;
  private final int centroids;
  private final float[] codebooks;
  private final byte[] codes;

  /**
   * @param codebooks {@code centroids * dim} values, laid out as described above
   * @param codes {@code rows * subspaces} bytes, row-major
   * @throws IllegalArgumentException if the sizes do not match
   */
  public PqCodes(int dim, int subspaces, int centroids, float[] codebooks, byte[] codes) {
    Objects.requireNonNull(codebooks, "codebooks");
    Objects.requireNonNull(codes, "codes");
    if (dim < 1 || subspaces < 1 || subspaces > dim) {
      throw new IllegalArgumentException("need 1 <= subspaces <= dim");
    }
    if (centroids < 1 || centroids > MAX_CENTROIDS) {
      throw new IllegalArgumentException("centroids must be between 1 and 256: " + centroids);
    }
    if (codebooks.length != (long) centroids * dim || codes.length % subspaces != 0) {
      throw new IllegalArgumentException("codebook or code array has the wrong size");
    }
    this.dim = dim;
    this.subspaces = subspaces;
    this.centroids = centroids;
    this.codebooks = codebooks.clone();
    this.codes = codes.clone();
  }

  /** First dimension of sub-vector {@code m} of {@code subspaces} sub-vectors over {@code dim}. */
  public static int offset(int m, int dim, int subspaces) {
    return (int) ((long) m * dim / subspaces);
  }

  public int dim() {
    return dim;
  }

  /** Number of sub-vectors, which is also the code bytes per row. */
  public int subspaces() {
    return subspaces;
  }

  /** Centroids per sub-vector. */
  public int centroids() {
    return centroids;
  }

  /** Number of rows. */
  public int rows() {
    return codes.length / subspaces;
  }

  /** A copy of the codebooks. */
  public float[] codebooks() {
    return codebooks.clone();
  }

  /** A copy of the codes, row-major. */
  public byte[] codes() {
    return codes.clone();
  }

  /** The code of sub-vector {@code m} of {@code row}, from 0 to {@code centroids - 1}. */
  public int code(int row, int m) {
    return Byte.toUnsignedInt(codes[row * subspaces + m]);
  }

  /** Bytes of the codebook part of the section, before the codes. */
  long codebookBytes() {
    return 8L + 4L * codebooks.length;
  }

  /** Writes the codes; used by the segment writer. */
  byte[] codeData() {
    return codes;
  }

  /** Writes the codebooks; used by the segment writer. */
  float[] codebookData() {
    return codebooks;
  }
}

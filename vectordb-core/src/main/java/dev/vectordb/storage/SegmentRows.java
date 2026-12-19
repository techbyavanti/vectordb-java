package dev.vectordb.storage;

import java.util.Objects;

/**
 * The rows of a segment to write ({@link SegmentWriter}), in row order. The arrays are not copied:
 * the writer reads them once, and the caller must not change them during the write.
 *
 * @param dim the vector dimension
 * @param rows the number of rows; each array holds at least this many entries
 * @param vectors row-major, {@code rows * dim} values, already normalized for cosine
 * @param ids one record ID per row
 * @param seqs one sequence number per row
 * @param metadata one {@link MetadataCodec} encoding per row
 */
@SuppressWarnings("ArrayRecordComponent") // a parameter object for one write; not compared or kept
public record SegmentRows(
    int dim, int rows, float[] vectors, String[] ids, long[] seqs, byte[][] metadata) {

  public SegmentRows {
    Objects.requireNonNull(vectors, "vectors");
    Objects.requireNonNull(ids, "ids");
    Objects.requireNonNull(seqs, "seqs");
    Objects.requireNonNull(metadata, "metadata");
  }
}

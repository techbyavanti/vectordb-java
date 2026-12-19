package dev.vectordb;

import dev.vectordb.storage.PqCodes;
import java.util.function.BooleanSupplier;

/**
 * Trains the product-quantization codebooks of a segment and encodes its rows (ADR-0005 decision
 * 7), as FAISS {@code ProductQuantizer} does: one k-means of up to 256 centroids for each
 * sub-vector, with L2 distance, on a sample of at most {@code 256 * 256} rows ({@link KMeans}). The
 * k-means runs {@value #ITERATIONS} iterations, as JVector {@code ProductQuantization}, not the 25
 * of FAISS, because the merge thread trains codebooks for every segment it writes. Stateless and
 * thread-safe.
 */
final class ProductQuantizer {

  /** k-means iterations per codebook (JVector {@code K_MEANS_ITERATIONS}). */
  static final int ITERATIONS = 6;

  private ProductQuantizer() {}

  /**
   * The number of sub-vectors for vectors of {@code dim} dimensions and sub-vectors of about {@code
   * subvectorDims} dimensions: {@code ceil(dim / subvectorDims)}.
   */
  static int subspaces(int dim, int subvectorDims) {
    return Math.min(dim, Math.max(1, (dim + subvectorDims - 1) / subvectorDims));
  }

  /**
   * Trains the codebooks on {@code rows} vectors and encodes them.
   *
   * @throws java.util.concurrent.CancellationException when {@code cancelled} returned true
   */
  static PqCodes encode(
      float[] vectors, int rows, int dim, int subvectorDims, BooleanSupplier cancelled) {
    int subspaces = subspaces(dim, subvectorDims);
    int centroids = Math.min(PqCodes.MAX_CENTROIDS, rows);
    float[] books = new float[centroids * dim];
    byte[] codes = new byte[rows * subspaces];
    for (int m = 0; m < subspaces; m++) {
      int from = PqCodes.offset(m, dim, subspaces);
      int size = PqCodes.offset(m + 1, dim, subspaces) - from;
      float[] sub = new float[rows * size];
      for (int row = 0; row < rows; row++) {
        System.arraycopy(vectors, row * dim + from, sub, row * size, size);
      }
      float[] book = KMeans.train(sub, rows, size, centroids, false, ITERATIONS, cancelled);
      System.arraycopy(book, 0, books, centroids * from, centroids * size);
      int[] assignment = KMeans.assign(sub, rows, size, book, centroids, false, cancelled);
      for (int row = 0; row < rows; row++) {
        codes[row * subspaces + m] = (byte) assignment[row];
      }
    }
    return new PqCodes(dim, subspaces, centroids, books, codes);
  }
}

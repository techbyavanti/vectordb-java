package dev.vectordb.eval;

import java.util.Arrays;
import java.util.Objects;

/**
 * A dense row-major matrix of floats: {@code rows} vectors of length {@code dim}. Equality is by
 * identity of {@code data}; instances are not used as map keys.
 *
 * <p>Thread-safe when no thread changes the array, which is not copied.
 */
@SuppressWarnings("ArrayRecordComponent")
public record FloatMatrix(float[] data, int rows, int dim) {

  public FloatMatrix {
    Objects.requireNonNull(data, "data");
    if (rows < 0 || dim < 1 || (long) rows * dim != data.length) {
      throw new IllegalArgumentException(
          "data length " + data.length + " does not match rows=" + rows + " dim=" + dim);
    }
  }

  /** Returns a copy of row {@code i}. */
  public float[] row(int i) {
    Objects.checkIndex(i, rows);
    return Arrays.copyOfRange(data, i * dim, i * dim + dim);
  }
}

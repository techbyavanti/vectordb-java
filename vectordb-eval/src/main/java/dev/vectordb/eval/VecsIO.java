package dev.vectordb.eval;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and writes the TEXMEX {@code .fvecs} and {@code .ivecs} formats (SIFT, GIST).
 *
 * <p>Each vector is stored as a little-endian {@code int32} dimension followed by that many
 * little-endian {@code float32} (fvecs) or {@code int32} (ivecs) values. All vectors in a file must
 * have the same dimension.
 *
 * <p>Stateless and thread-safe.
 */
public final class VecsIO {

  private VecsIO() {}

  /** Reads every vector. */
  public static FloatMatrix readFvecs(Path file) throws IOException {
    return readFvecs(file, Integer.MAX_VALUE);
  }

  /** Reads at most {@code limit} vectors from the start of the file. */
  public static FloatMatrix readFvecs(Path file, int limit) throws IOException {
    try (DataInputStream in = open(file)) {
      List<float[]> rows = new ArrayList<>();
      int dim = -1;
      byte[] buf = null;
      while (rows.size() < limit) {
        int d = readDim(in);
        if (d < 0) {
          break;
        }
        if (dim == -1) {
          dim = d;
          buf = new byte[4 * dim];
        } else if (d != dim) {
          throw new IOException(
              file + ": vector " + rows.size() + " has dim " + d + ", expected " + dim);
        }
        in.readFully(buf);
        float[] v = new float[dim];
        ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v);
        rows.add(v);
      }
      if (dim == -1) {
        throw new IOException(file + ": empty file");
      }
      float[] data = new float[Math.multiplyExact(rows.size(), dim)];
      for (int i = 0; i < rows.size(); i++) {
        System.arraycopy(rows.get(i), 0, data, i * dim, dim);
      }
      return new FloatMatrix(data, rows.size(), dim);
    }
  }

  /** Reads every vector of an ivecs file. Rows may not be ragged. */
  public static int[][] readIvecs(Path file) throws IOException {
    return readIvecs(file, Integer.MAX_VALUE);
  }

  /** Reads at most {@code limit} vectors from the start of an ivecs file. */
  public static int[][] readIvecs(Path file, int limit) throws IOException {
    try (DataInputStream in = open(file)) {
      List<int[]> rows = new ArrayList<>();
      int dim = -1;
      byte[] buf = null;
      while (rows.size() < limit) {
        int d = readDim(in);
        if (d < 0) {
          break;
        }
        if (dim == -1) {
          dim = d;
          buf = new byte[4 * dim];
        } else if (d != dim) {
          throw new IOException(
              file + ": vector " + rows.size() + " has dim " + d + ", expected " + dim);
        }
        in.readFully(buf);
        int[] v = new int[dim];
        ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(v);
        rows.add(v);
      }
      return rows.toArray(new int[0][]);
    }
  }

  public static void writeFvecs(Path file, FloatMatrix m) throws IOException {
    try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 16)) {
      ByteBuffer bb = ByteBuffer.allocate(4 + 4 * m.dim()).order(ByteOrder.LITTLE_ENDIAN);
      for (int i = 0; i < m.rows(); i++) {
        bb.clear();
        bb.putInt(m.dim());
        for (int j = 0; j < m.dim(); j++) {
          bb.putFloat(m.data()[i * m.dim() + j]);
        }
        out.write(bb.array(), 0, bb.position());
      }
    }
  }

  public static void writeIvecs(Path file, int[][] rows) throws IOException {
    try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 16)) {
      for (int[] row : rows) {
        ByteBuffer bb = ByteBuffer.allocate(4 + 4 * row.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(row.length);
        for (int x : row) {
          bb.putInt(x);
        }
        out.write(bb.array());
      }
    }
  }

  private static DataInputStream open(Path file) throws IOException {
    InputStream raw = Files.newInputStream(file);
    return new DataInputStream(new BufferedInputStream(raw, 1 << 16));
  }

  /** Returns the next dimension header, or -1 at a clean end of file. */
  private static int readDim(DataInputStream in) throws IOException {
    byte[] b = new byte[4];
    int n = in.readNBytes(b, 0, 4);
    if (n == 0) {
      return -1;
    }
    if (n < 4) {
      throw new EOFException("truncated dimension header");
    }
    int d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt();
    if (d < 1) {
      throw new IOException("invalid dimension " + d);
    }
    return d;
  }
}

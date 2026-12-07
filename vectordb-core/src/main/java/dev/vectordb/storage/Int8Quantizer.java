package dev.vectordb.storage;

import java.util.Arrays;
import java.util.Random;

/**
 * Per-dimension 8-bit scalar quantization (ADR-0005).
 *
 * <p>Each dimension {@code j} has its own range {@code [lo_j, lo_j + 255 * step_j]}, as in FAISS
 * {@code QT_8bit}. The range comes from the 0.1% and 99.9% quantiles of that dimension (the FAISS
 * {@code RS_quantiles} rule), computed on at most {@link #SAMPLE_ROWS} rows drawn with a fixed
 * seed, as Lucene's {@code ScalarQuantizer} samples. Values outside the range are clipped.
 *
 * <p>Encode: {@code code = round((x - lo) / step)}, clipped to 0..255, stored as an unsigned byte.
 * Decode: {@code lo + code * step}.
 *
 * <p>This class is stateless and thread-safe.
 */
public final class Int8Quantizer {

  /** Rows sampled to compute the ranges (Lucene samples 25,000 vectors). */
  public static final int SAMPLE_ROWS = 25_000;

  /** Fraction clipped from each tail of each dimension. */
  public static final double TAIL = 0.001;

  private static final long SEED = 42;

  /** Per-dimension range: lower bound and step (range / 255). A step of 0 means constant. */
  @SuppressWarnings("ArrayRecordComponent") // Small arrays, one per segment.
  public record Params(float[] lo, float[] step) {}

  private Int8Quantizer() {}

  /** Computes the per-dimension ranges of {@code rows} row-major vectors. */
  public static Params train(float[] vectors, int rows, int dim) {
    int[] sample = sampleRows(rows);
    int n = sample.length;
    float[] lo = new float[dim];
    float[] step = new float[dim];
    if (n == 0) {
      return new Params(lo, step);
    }
    int o = (int) (TAIL * n);
    float[] column = new float[n];
    for (int j = 0; j < dim; j++) {
      for (int i = 0; i < n; i++) {
        column[i] = vectors[sample[i] * dim + j];
      }
      Arrays.sort(column);
      float min = column[o];
      float max = column[n - 1 - o];
      lo[j] = min;
      step[j] = (max - min) / 255f;
    }
    return new Params(lo, step);
  }

  /** Row indices to sample: all rows, or a fixed-seed reservoir sample of {@link #SAMPLE_ROWS}. */
  private static int[] sampleRows(int rows) {
    if (rows <= SAMPLE_ROWS) {
      int[] all = new int[rows];
      for (int i = 0; i < rows; i++) {
        all[i] = i;
      }
      return all;
    }
    Random rnd = new Random(SEED);
    int[] reservoir = new int[SAMPLE_ROWS];
    for (int i = 0; i < rows; i++) {
      if (i < SAMPLE_ROWS) {
        reservoir[i] = i;
      } else {
        int r = rnd.nextInt(i + 1);
        if (r < SAMPLE_ROWS) {
          reservoir[r] = i;
        }
      }
    }
    return reservoir;
  }

  /** Encodes one value of dimension {@code j}. */
  public static int encode(float x, Params p, int j) {
    float s = p.step()[j];
    if (s == 0f) {
      return 0;
    }
    long q = Math.round((x - p.lo()[j]) / s);
    return (int) Math.max(0, Math.min(255, q));
  }

  /** Decodes one code of dimension {@code j}. */
  public static float decode(int code, Params p, int j) {
    return p.lo()[j] + code * p.step()[j];
  }
}

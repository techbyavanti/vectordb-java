package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

/** k-means of the IVF lists (ADR-0004 decision 9). */
class KMeansTest {

  private static final int DIM = 6;

  /** {@code perCluster} rows around each of {@code clusters} centers far apart, cluster-major. */
  private static float[] blobs(int clusters, int perCluster, long seed) {
    Random rnd = new Random(seed);
    float[] v = new float[clusters * perCluster * DIM];
    for (int c = 0; c < clusters; c++) {
      for (int i = 0; i < perCluster; i++) {
        int base = (c * perCluster + i) * DIM;
        for (int j = 0; j < DIM; j++) {
          float center = j == c % DIM ? 100f * (1 + c / DIM) : 0f;
          v[base + j] = center + (float) rnd.nextGaussian();
        }
      }
    }
    return v;
  }

  @Test
  void separatedClustersGetOneCentroidEach() {
    int clusters = 4;
    int per = 200;
    float[] v = blobs(clusters, per, 1);
    int rows = clusters * per;
    float[] centroids = KMeans.train(v, rows, DIM, clusters, false, () -> false);
    int[] assignment = KMeans.assign(v, rows, DIM, centroids, clusters, false, () -> false);
    Set<Integer> used = new HashSet<>();
    for (int c = 0; c < clusters; c++) {
      int list = assignment[c * per];
      for (int i = 0; i < per; i++) {
        assertEquals(list, assignment[c * per + i], "cluster " + c + " is in one list");
      }
      used.add(list);
    }
    assertEquals(clusters, used.size(), "each cluster has its own list");
  }

  @Test
  void theSameInputGivesTheSameCentroids() {
    float[] v = blobs(5, 100, 2);
    float[] a = KMeans.train(v, 500, DIM, 22, false, () -> false);
    float[] b = KMeans.train(v, 500, DIM, 22, false, () -> false);
    assertArrayEquals(a, b);
  }

  @Test
  void noListStaysEmptyWhenThereAreMoreListsThanClusters() {
    float[] v = blobs(2, 300, 3);
    int k = 24;
    float[] centroids = KMeans.train(v, 600, DIM, k, false, () -> false);
    int[] counts = new int[k];
    for (int list : KMeans.assign(v, 600, DIM, centroids, k, false, () -> false)) {
      counts[list]++;
    }
    for (int list = 0; list < k; list++) {
      assertNotEquals(0, counts[list], "list " + list + " has rows");
    }
  }

  @Test
  void sphericalCentroidsHaveUnitLength() {
    float[] v = blobs(3, 100, 4);
    int k = 7;
    float[] centroids = KMeans.train(v, 300, DIM, k, true, () -> false);
    for (int c = 0; c < k; c++) {
      double s = 0;
      for (int j = 0; j < DIM; j++) {
        s += (double) centroids[c * DIM + j] * centroids[c * DIM + j];
      }
      assertEquals(1.0, s, 1e-5, "centroid " + c);
    }
  }

  @Test
  void oneListPerRowIsAllowed() {
    float[] v = blobs(1, 9, 5);
    float[] centroids = KMeans.train(v, 9, DIM, 9, false, () -> false);
    int[] assignment = KMeans.assign(v, 9, DIM, centroids, 9, false, () -> false);
    assertEquals(9, new HashSet<>(Arrays.stream(assignment).boxed().toList()).size());
  }

  @Test
  void rejectsMoreListsThanRows() {
    float[] v = blobs(1, 3, 6);
    assertThrows(
        IllegalArgumentException.class, () -> KMeans.train(v, 3, DIM, 4, false, () -> false));
  }

  @Test
  void stopsWhenCancelled() {
    float[] v = blobs(2, 100, 7);
    assertThrows(
        CancellationException.class, () -> KMeans.train(v, 200, DIM, 4, false, () -> true));
  }
}

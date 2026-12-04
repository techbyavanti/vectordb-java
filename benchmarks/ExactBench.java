package dev.vectordb.bench;

import dev.vectordb.Metric;
import dev.vectordb.VectorCollection;
import dev.vectordb.VectorRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Exact-search latency at 50,000 x 128, cosine. Same workload as the Python benchmark. */
public final class ExactBench {
    public static void main(String[] args) {
        int n = 50_000, dim = 128, queries = 200, k = 10;
        Random rng = new Random(0);
        float[][] x = new float[n][dim];
        for (float[] row : x) for (int j = 0; j < dim; j++) row[j] = (float) rng.nextGaussian();

        VectorCollection col = new VectorCollection(dim, Metric.COSINE);
        long t0 = System.nanoTime();
        List<VectorRecord> batch = new ArrayList<>(10_000);
        for (int i = 0; i < n; i++) {
            batch.add(new VectorRecord(Integer.toString(i), x[i]));
            if (batch.size() == 10_000) { col.upsert(batch); batch.clear(); }
        }
        col.upsert(batch);
        double buildS = (System.nanoTime() - t0) / 1e9;

        float[][] qs = new float[queries][dim];
        for (float[] q : qs) for (int j = 0; j < dim; j++) q[j] = (float) rng.nextGaussian();
        for (int w = 0; w < 20; w++) col.search(qs[w], k, null); // JIT warm-up
        double[] lat = new double[queries];
        for (int i = 0; i < queries; i++) {
            long s = System.nanoTime();
            col.search(qs[i], k, null);
            lat[i] = (System.nanoTime() - s) / 1e6;
        }
        java.util.Arrays.sort(lat);
        System.out.printf("records=%d dim=%d k=%d queries=%d%n", n, dim, k, queries);
        System.out.printf("build: %.2fs (%,.0f records/s)%n", buildS, n / buildS);
        System.out.printf("latency p50=%.2fms p95=%.2fms%n",
                lat[queries / 2], lat[(int) (queries * 0.95)]);
    }
}

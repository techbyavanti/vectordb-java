package dev.vectordb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.function.Predicate;

/**
 * An in-memory collection with exact top-k search.
 *
 * <p>Vectors are stored in one flat row-major {@code float[]}. Search scores fixed-size blocks
 * of rows in place, so no per-query copy of the vectors is made.
 *
 * <p>Deletes mark a row dead (a tombstone). Dead rows are skipped during search.
 *
 * <p>Not thread-safe. Callers must provide external synchronization.
 *
 * <p>Limit: a Java array holds at most about 2^31 elements. At dimension 128, one flat array
 * holds about 16 million vectors. Phase 1 segments (see ADR-0001) remove this limit.
 */
public final class VectorCollection {

    /** Rows scored per block. Chosen so the score buffer fits in L1 cache. */
    static final int BLOCK_ROWS = 4096;

    private final int dim;
    private final Metric metric;

    private float[] data = new float[0];
    private float[] sqNorms = new float[0];
    private boolean[] alive = new boolean[0];
    private final List<String> ids = new ArrayList<>();
    private final List<Map<String, Object>> metas = new ArrayList<>();
    private final Map<String, Integer> rowOf = new HashMap<>();

    private int rows; // rows in use, including dead rows
    private int count; // live records

    public VectorCollection(int dim, Metric metric) {
        if (dim < 1) {
            throw new IllegalArgumentException("dim must be at least 1");
        }
        this.dim = dim;
        this.metric = java.util.Objects.requireNonNull(metric, "metric");
    }

    public int dim() {
        return dim;
    }

    public Metric metric() {
        return metric;
    }

    public int size() {
        return count;
    }

    /**
     * Inserts or replaces records. The batch is validated first. If any record is invalid,
     * nothing is written.
     */
    public void upsert(Collection<VectorRecord> records) {
        List<VectorRecord> batch = List.copyOf(records);
        for (VectorRecord r : batch) {
            validate(r);
        }
        for (VectorRecord r : batch) {
            apply(r);
        }
    }

    /** Deletes records by ID. Unknown IDs are ignored. Returns the number removed. */
    public int delete(Collection<String> recordIds) {
        int removed = 0;
        for (String id : recordIds) {
            Integer row = rowOf.remove(id);
            if (row == null) {
                continue;
            }
            alive[row] = false;
            ids.set(row, null);
            metas.set(row, null);
            removed++;
        }
        count -= removed;
        return removed;
    }

    /** Returns the stored record. For cosine collections the vector is the unit-length form. */
    public Optional<VectorRecord> get(String id) {
        Integer row = rowOf.get(id);
        if (row == null) {
            return Optional.empty();
        }
        float[] v = Arrays.copyOfRange(data, row * dim, row * dim + dim);
        return Optional.of(new VectorRecord(id, v, metas.get(row)));
    }

    /**
     * Exact top-k search over live records that pass {@code filter} (or all records when
     * {@code filter} is null). Results are sorted best first.
     */
    public List<Hit> search(float[] query, int k, Predicate<Map<String, Object>> filter) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be at least 1");
        }
        checkVector(query, "query");
        float[] q = query.clone();
        if (metric == Metric.COSINE) {
            VectorMath.normalizeInPlace(q);
        }
        float qq = VectorMath.dot(q, q);

        PriorityQueue<Scored> heap = new PriorityQueue<>(Comparator.comparingDouble(Scored::score));
        float[] block = new float[BLOCK_ROWS];
        for (int start = 0; start < rows; start += BLOCK_ROWS) {
            int n = Math.min(BLOCK_ROWS, rows - start);
            VectorMath.scoreRows(metric, q, qq, data, sqNorms, dim, start, n, block);
            for (int i = 0; i < n; i++) {
                int row = start + i;
                if (!alive[row]) {
                    continue;
                }
                if (filter != null && !filter.test(metas.get(row))) {
                    continue;
                }
                float s = block[i];
                if (heap.size() < k) {
                    heap.add(new Scored(row, s));
                } else if (s > heap.peek().score()) {
                    heap.poll();
                    heap.add(new Scored(row, s));
                }
            }
        }

        List<Scored> best = new ArrayList<>(heap);
        best.sort(Comparator.comparingDouble(Scored::score).reversed());
        List<Hit> hits = new ArrayList<>(best.size());
        for (Scored sc : best) {
            hits.add(new Hit(ids.get(sc.row()), sc.score(), metas.get(sc.row())));
        }
        return hits;
    }

    // ----- internals -------------------------------------------------------

    private void validate(VectorRecord r) {
        if (r.id() == null || r.id().isEmpty()) {
            throw new IllegalArgumentException("id must be a non-empty string");
        }
        checkVector(r.vector(), "vector of record " + r.id());
    }

    private void checkVector(float[] v, String what) {
        if (v == null) {
            throw new IllegalArgumentException(what + " is null");
        }
        if (v.length != dim) {
            throw new IllegalArgumentException(
                    "expected " + what + " of dim " + dim + ", got " + v.length);
        }
        for (float x : v) {
            if (!Float.isFinite(x)) {
                throw new IllegalArgumentException(what + " contains NaN or infinity");
            }
        }
    }

    private void apply(VectorRecord r) {
        float[] v = r.vector().clone();
        if (metric == Metric.COSINE) {
            VectorMath.normalizeInPlace(v);
        }
        Integer existing = rowOf.get(r.id());
        int row;
        if (existing == null) {
            row = appendRow(r.id());
            rowOf.put(r.id(), row);
            count++;
        } else {
            row = existing;
        }
        System.arraycopy(v, 0, data, row * dim, dim);
        sqNorms[row] = VectorMath.dot(v, v);
        alive[row] = true;
        metas.set(row, r.metadata());
    }

    private int appendRow(String id) {
        if (rows == alive.length) {
            grow();
        }
        int row = rows++;
        ids.add(id);
        metas.add(null);
        return row;
    }

    private void grow() {
        int cap = Math.max(16, alive.length * 2);
        data = Arrays.copyOf(data, cap * dim);
        sqNorms = Arrays.copyOf(sqNorms, cap);
        alive = Arrays.copyOf(alive, cap);
    }

    private record Scored(int row, float score) {}
}

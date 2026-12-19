"""Vector search without a database: NumPy brute force and FAISS on one ANN dataset (plan Phase 7 item 4).

Measures, one query at a time on one thread, for the first --rows base vectors:
  numpy exact    - a float32 matrix-vector product and argpartition
  faiss flat     - faiss.IndexFlatL2 / IndexFlatIP (exact)
  faiss hnsw     - faiss.IndexHNSWFlat with M = 16 and efConstruction = 100 (as this project),
                   for each --ef value
Recall@k uses the ann-benchmarks rule: a hit counts when its distance is at most the true k-th
distance + 1e-3. The ground truth is a float64 brute force over the same rows.

NoDatabaseReport (vectordb-bench) runs this script and puts its rows in the same report.

  .venv/bin/python -I scripts/eval/index_libraries.py --dataset sift-128-euclidean --rows 100000 \
      --out target/no-vectordb/python-100000.json
"""

import argparse
import json
import os
import sys
import time
from pathlib import Path

# One thread for every library, before NumPy and FAISS load their thread pools.
for var in ("OMP_NUM_THREADS", "OPENBLAS_NUM_THREADS", "VECLIB_MAXIMUM_THREADS", "MKL_NUM_THREADS"):
    os.environ[var] = "1"

import faiss  # noqa: E402
import numpy as np  # noqa: E402

TIE_EPSILON = 1e-3


def read_fvecs(path: Path, limit: int) -> np.ndarray:
    raw = np.fromfile(path, dtype=np.int32)
    dim = int(raw[0])
    rows = raw.reshape(-1, dim + 1)[:limit, 1:]
    return np.ascontiguousarray(rows.view(np.float32))


def normalize(x: np.ndarray) -> np.ndarray:
    norms = np.linalg.norm(x, axis=1, keepdims=True)
    norms[norms == 0] = 1
    return np.ascontiguousarray(x / norms, dtype=np.float32)


def distances64(base: np.ndarray, q: np.ndarray, l2: bool) -> np.ndarray:
    """Distances in float64: squared L2, or 1 - dot product for unit vectors."""
    b = base.astype(np.float64)
    qq = q.astype(np.float64)
    if l2:
        return ((b - qq) ** 2).sum(axis=1)
    return 1.0 - b @ qq


def ground_truth(base, queries, k, l2):
    truth = []
    for q in queries:
        d = distances64(base, q, l2)
        top = np.argpartition(d, k)[:k]
        top = top[np.argsort(d[top])]
        truth.append((top, d))
    return truth


def recall(found, truth, k):
    total = 0.0
    for ids, (top, d) in zip(found, truth):
        kth = d[top[k - 1]]
        total += sum(1 for i in ids[:k] if i >= 0 and d[i] <= kth + TIE_EPSILON) / k
    return total / len(found)


def timed(search, queries, warmup):
    for q in queries[:warmup]:
        search(q)
    lat = []
    found = []
    for q in queries:
        t = time.perf_counter()
        ids = search(q)
        lat.append((time.perf_counter() - t) * 1000)
        found.append(ids)
    lat.sort()
    return found, lat


def pct(lat, p):
    return lat[min(len(lat) - 1, int(p * len(lat)))]


def row(option, setting, rows, found, lat, truth, k, build_s, memory_bytes):
    r = {
        "option": option,
        "setting": setting,
        "rows": rows,
        f"recall@{k} (ties)": recall(found, truth, k),
        "p50 ms": pct(lat, 0.50),
        "p95 ms": pct(lat, 0.95),
        "load or build s": build_s,
        "data and index MB": memory_bytes / 1e6,
    }
    print(r, file=sys.stderr)
    return r


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="data")
    ap.add_argument("--dataset", required=True)
    ap.add_argument("--rows", type=int, required=True)
    ap.add_argument("--queries", type=int, default=1000)
    ap.add_argument("--warmup", type=int, default=200)
    ap.add_argument("--k", type=int, default=10)
    ap.add_argument("--ef", default="40,100")
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    faiss.omp_set_num_threads(1)

    root = Path(a.data) / a.dataset
    meta = json.loads((root / "meta.json").read_text())
    l2 = meta["metric"] in ("euclidean", "l2")
    base = read_fvecs(root / "base.fvecs", a.rows)
    queries = read_fvecs(root / "query.fvecs", a.queries)
    if not l2:
        base, queries = normalize(base), normalize(queries)
    k = a.k
    truth = ground_truth(base, queries, k, l2)
    rows = []

    t = time.perf_counter()
    norms = (base * base).sum(axis=1) if l2 else None
    prep_s = time.perf_counter() - t

    def numpy_search(q):
        # NumPy 2 on macOS (Accelerate) can report floating-point errors from a float32 matmul that
        # has none (the values are finite and far from overflow); the float64 ground truth checks
        # the results, so the flags are ignored for this one product.
        with np.errstate(all="ignore"):
            s = base @ q
        d = norms - 2 * s if l2 else -s
        top = np.argpartition(d, k)[:k]
        return top[np.argsort(d[top])]

    found, lat = timed(numpy_search, queries, a.warmup)
    mem = base.nbytes + (norms.nbytes if norms is not None else 0)
    rows.append(row("numpy exact", "-", len(base), found, lat, truth, k, prep_s, mem))

    t = time.perf_counter()
    flat = faiss.IndexFlatL2(base.shape[1]) if l2 else faiss.IndexFlatIP(base.shape[1])
    flat.add(base)
    flat_s = time.perf_counter() - t
    found, lat = timed(lambda q: flat.search(q.reshape(1, -1), k)[1][0], queries, a.warmup)
    mem = len(faiss.serialize_index(flat))
    rows.append(row("faiss flat", "-", len(base), found, lat, truth, k, flat_s, mem))
    del flat

    metric = faiss.METRIC_L2 if l2 else faiss.METRIC_INNER_PRODUCT
    t = time.perf_counter()
    hnsw = faiss.IndexHNSWFlat(base.shape[1], 16, metric)
    hnsw.hnsw.efConstruction = 100
    hnsw.add(base)
    hnsw_s = time.perf_counter() - t
    mem = len(faiss.serialize_index(hnsw))
    for ef in [int(x) for x in a.ef.split(",")]:
        hnsw.hnsw.efSearch = ef
        found, lat = timed(lambda q: hnsw.search(q.reshape(1, -1), k)[1][0], queries, a.warmup)
        rows.append(row("faiss hnsw", f"efSearch {ef}", len(base), found, lat, truth, k, hnsw_s, mem))

    Path(a.out).parent.mkdir(parents=True, exist_ok=True)
    Path(a.out).write_text(
        json.dumps({"faiss": faiss.__version__, "numpy": np.__version__, "rows": rows}, indent=2)
    )


if __name__ == "__main__":
    main()

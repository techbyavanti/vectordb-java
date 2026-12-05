# Exact search baseline

Generated: 2026-12-04T22:26:43.938079Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: all

## Results

| dataset | metric | rows | dim | queries | ground truth | recall@10 | recall@10 (ties) | p50 ms | p95 ms | p99 ms | QPS | build s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| synthetic-gaussian | cosine | 50000 | 128 | 1000 | brute force | 1.0000 | 1.0000 | 1.7393 | 1.7792 | 1.8034 | 572.6334 | 0.0378 |
| sift-128-euclidean | l2 | 1000000 | 128 | 1000 | file | 0.9989 | 1.0000 | 38.1390 | 38.8515 | 40.0976 | 26.1545 | 0.7097 |
| glove-100-angular | cosine | 1183514 | 100 | 1000 | file | 1.0000 | 1.0000 | 32.1133 | 34.1081 | 38.7520 | 30.5905 | 1.3606 |

## Notes

- Latency is single-thread wall time per query, after warm-up, measured with System.nanoTime.
- Ground truth: the dataset's file when all rows are indexed; otherwise an independent double-precision brute force.
- recall@k compares IDs. recall@k (ties) counts a result whose exact distance is at most the true k-th distance plus 1e-3 (ann-benchmarks rule); it is the primary measure, because datasets such as SIFT contain duplicate vectors.

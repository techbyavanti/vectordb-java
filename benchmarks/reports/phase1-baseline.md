# Phase 1: durable exact search against the Phase 0 baseline

Generated: 2026-12-07T19:17:37.422054Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: all
- memtable limit: 10000
- int8 oversample: 4

## Results

| dataset | rows | storage | recall@10 (ties) | p50 ms | p95 ms | QPS | disk MB | write s | Phase 0 p50 ms | p50 vs Phase 0 |
|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | FLOAT32 | 1.0000 | 68.1838 | 77.9311 | 14.2827 | 545.9260 | 39.1813 | 71.4644 | 0.9541 |
| sift-128-euclidean | 1000000 | INT8 | 1.0000 | 85.9919 | 93.3030 | 11.4569 | 677.9356 | 47.5066 | 71.4644 | 1.2033 |
| glove-100-angular | 1183514 | FLOAT32 | 1.0000 | 59.5474 | 68.0143 | 16.3022 | 513.7753 | 39.4933 | 63.5641 | 0.9368 |
| glove-100-angular | 1183514 | INT8 | 0.9999 | 82.2760 | 99.8342 | 11.6654 | 636.8723 | 57.5176 | 63.5641 | 1.2944 |

## Notes

- Phase 0 = the in-memory VectorCollection (BaselineReport code), measured in this run just before Phase 1. Phase 1 = DurableCollection: written in batches of 1,000 (flushes and compactions included), reopened, and searched from memory-mapped segments. The page cache is warm.
- p50 vs Phase 0 = Phase 1 p50 / Phase 0 p50 (below 1 is faster). Cold reads: cold-read.md.
- Ground truth: the dataset's file. recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).

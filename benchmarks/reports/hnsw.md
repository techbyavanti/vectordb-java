# HNSW: recall against latency

Generated: 2026-12-08T03:07:54.822321Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 12288
- jvm_args: [-Xmx12g, --enable-native-access=ALL-UNNAMED]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: all
- M: 16
- efConstruction: 100
- minRows (smallest graph segment): 20000
- memtable limit: 10000
- seed: 42

## Results

| dataset | rows | efSearch | recall@10 (ties) | p50 ms | p95 ms | QPS | speedup | segments | graph segments | exact rows | graph MB (level 0) | write s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | exact | 1.0000 | 33.3393 | 33.9932 | 29.8911 | 1.0000 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 10 | 0.8144 | 1.5407 | 1.5998 | 649.5799 | 21.6389 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 20 | 0.9012 | 1.6318 | 1.7170 | 611.1072 | 20.4305 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 40 | 0.9611 | 1.8063 | 1.8997 | 557.8549 | 18.4577 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 80 | 0.9848 | 2.1284 | 2.3078 | 475.2117 | 15.6642 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 160 | 0.9962 | 2.6877 | 2.9893 | 378.8558 | 12.4045 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| sift-128-euclidean | 1000000 | 320 | 0.9987 | 3.6248 | 4.1537 | 282.0338 | 9.1977 | 9 | 5 | 40000 | 126.7200 | 256.0005 |
| glove-100-angular | 1183514 | exact | 1.0000 | 31.1266 | 31.9902 | 31.9311 | 1.0000 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 10 | 0.6298 | 1.9635 | 2.0438 | 509.1057 | 15.8526 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 20 | 0.7394 | 2.1315 | 2.2886 | 458.4644 | 14.6028 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 40 | 0.8252 | 2.4098 | 2.5881 | 415.6602 | 12.9167 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 80 | 0.8852 | 2.9214 | 3.2022 | 344.2322 | 10.6546 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 160 | 0.9312 | 3.9131 | 4.4020 | 259.1042 | 7.9545 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| glove-100-angular | 1183514 | 320 | 0.9625 | 5.6679 | 6.3805 | 181.9569 | 5.4918 | 14 | 7 | 63514 | 147.8400 | 413.5525 |
| fiqa-768-bge-base-en-v1.5 | 57638 | exact | 1.0000 | 18.7718 | 19.2505 | 53.0215 | 1.0000 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10 | 1.0000 | 18.7581 | 19.1828 | 53.1214 | 1.0007 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20 | 1.0000 | 18.7752 | 19.7013 | 52.6557 | 0.9998 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 40 | 1.0000 | 18.6995 | 19.4407 | 53.2440 | 1.0039 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 80 | 1.0000 | 18.6835 | 19.5666 | 53.1294 | 1.0047 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 160 | 1.0000 | 18.7925 | 19.8531 | 52.7740 | 0.9989 | 6 | 0 | 57638 | 0.0000 | 1.3339 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 320 | 1.0000 | 18.9454 | 19.9622 | 52.3268 | 0.9908 | 6 | 0 | 57638 | 0.0000 | 1.3339 |

## Notes

- Each dataset is written to one DurableCollection in batches of 1,000; flushes and compactions (with graph builds) are in 'write s'. The collection is then reopened for each row. The page cache is warm.
- exact = the same collection reopened with graphs off. speedup = exact p50 / p50, measured in this run (lesson L20).
- Search visits every segment: graph segments with HNSW, smaller segments and the memtable exactly. 'exact rows' = rows outside graphs.
- recall@k (ties) uses the ann-benchmarks rule (1e-3 slack); ground truth is the dataset's file when all rows are indexed, otherwise a double-precision brute force.

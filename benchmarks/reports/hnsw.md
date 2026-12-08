# HNSW: recall against latency

Generated: 2026-12-07T20:01:39.681552Z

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
- M: 16
- efConstruction: 100
- minRows (smallest graph segment): 20000
- memtable limit: 10000
- seed: 42

## Results

| dataset | rows | efSearch | recall@10 (ties) | p50 ms | p95 ms | QPS | speedup | segments | graph segments | exact rows | graph MB (level 0) | write s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | exact | 1.0000 | 65.8324 | 66.9971 | 15.1147 | 1.0000 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 10 | 0.8144 | 3.1014 | 3.3419 | 319.4581 | 21.2268 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 20 | 0.9012 | 3.3750 | 3.5765 | 296.7263 | 19.5061 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 40 | 0.9611 | 3.7813 | 4.1426 | 262.0564 | 17.4098 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 80 | 0.9848 | 4.5185 | 5.3855 | 220.2477 | 14.5694 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 160 | 0.9962 | 5.9633 | 7.1631 | 168.4316 | 11.0395 | 9 | 5 | 40000 | 126.7200 | 543.1324 |
| sift-128-euclidean | 1000000 | 320 | 0.9987 | 8.4245 | 9.9255 | 121.6463 | 7.8144 | 9 | 5 | 40000 | 126.7200 | 543.1324 |

## Notes

- Each dataset is written to one DurableCollection in batches of 1,000; flushes and compactions (with graph builds) are in 'write s'. The collection is then reopened for each row. The page cache is warm.
- exact = the same collection reopened with graphs off. speedup = exact p50 / p50, measured in this run (lesson L20).
- Search visits every segment: graph segments with HNSW, smaller segments and the memtable exactly. 'exact rows' = rows outside graphs.
- recall@k (ties) uses the ann-benchmarks rule (1e-3 slack); ground truth is the dataset's file when all rows are indexed, otherwise a double-precision brute force.

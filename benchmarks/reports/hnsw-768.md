# HNSW: recall against latency

Generated: 2026-12-08T03:09:57.652363Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 8192
- jvm_args: [-Xmx8g, --enable-native-access=ALL-UNNAMED]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: all
- M: 16
- efConstruction: 100
- minRows (smallest graph segment): 5000
- memtable limit: 10000
- seed: 42

## Results

| dataset | rows | efSearch | recall@10 (ties) | p50 ms | p95 ms | QPS | speedup | segments | graph segments | exact rows | graph MB (level 0) | write s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| fiqa-768-bge-base-en-v1.5 | 57638 | exact | 1.0000 | 18.2240 | 18.5788 | 54.7241 | 1.0000 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10 | 0.8827 | 0.6105 | 0.8010 | 1569.0170 | 29.8529 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20 | 0.9411 | 0.8767 | 1.1102 | 1121.3297 | 20.7878 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 40 | 0.9768 | 1.3983 | 1.7324 | 710.5526 | 13.0334 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 80 | 0.9913 | 2.2858 | 2.8666 | 432.4390 | 7.9727 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 160 | 0.9956 | 3.7832 | 4.7305 | 261.2912 | 4.8171 | 6 | 6 | 0 | 7.6082 | 32.1097 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 320 | 0.9985 | 6.2488 | 7.7616 | 158.4685 | 2.9164 | 6 | 6 | 0 | 7.6082 | 32.1097 |

## Notes

- Each dataset is written to one DurableCollection in batches of 1,000; flushes and compactions (with graph builds) are in 'write s'. The collection is then reopened for each row. The page cache is warm.
- exact = the same collection reopened with graphs off. speedup = exact p50 / p50, measured in this run (lesson L20).
- Search visits every segment: graph segments with HNSW, smaller segments and the memtable exactly. 'exact rows' = rows outside graphs.
- recall@k (ties) uses the ann-benchmarks rule (1e-3 slack); ground truth is the dataset's file when all rows are indexed, otherwise a double-precision brute force.

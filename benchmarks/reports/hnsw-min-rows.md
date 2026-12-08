# HNSW: recall against latency

Generated: 2026-12-08T07:49:10.641310Z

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
- minRows (smallest graph segment): [20000, 10000, 5000]
- memtable limit: 10000
- seed: 42

## Results

| dataset | rows | minRows | efSearch | recall@10 (ties) | p50 ms | p95 ms | QPS | speedup | segments | graph segments | exact rows | graph MB (level 0) | write s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| fiqa-768-bge-base-en-v1.5 | 57638 | - | exact | 1.0000 | 18.2932 | 19.0148 | 54.2747 | 1.0000 | 6 | 0 | 57638 | 0.0000 | 1.8702 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20000 | 20 | 1.0000 | 18.4173 | 19.0118 | 54.0639 | 0.9933 | 6 | 0 | 57638 | 0.0000 | 1.8702 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20000 | 40 | 1.0000 | 18.4783 | 19.1406 | 53.7585 | 0.9900 | 6 | 0 | 57638 | 0.0000 | 1.8702 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20000 | 80 | 1.0000 | 18.5273 | 19.0378 | 53.7380 | 0.9874 | 6 | 0 | 57638 | 0.0000 | 1.8702 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 20000 | 160 | 1.0000 | 18.5702 | 19.3638 | 53.5924 | 0.9851 | 6 | 0 | 57638 | 0.0000 | 1.8702 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10000 | 20 | 0.9501 | 3.2570 | 3.5249 | 303.5760 | 5.6165 | 6 | 5 | 7638 | 6.6000 | 27.9667 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10000 | 40 | 0.9801 | 3.7006 | 3.9963 | 269.6726 | 4.9433 | 6 | 5 | 7638 | 6.6000 | 27.9667 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10000 | 80 | 0.9926 | 4.4663 | 4.9871 | 222.5742 | 4.0958 | 6 | 5 | 7638 | 6.6000 | 27.9667 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 10000 | 160 | 0.9963 | 5.7379 | 6.6015 | 173.0718 | 3.1881 | 6 | 5 | 7638 | 6.6000 | 27.9667 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 5000 | 20 | 0.9411 | 0.9246 | 1.1688 | 1059.9292 | 19.7844 | 6 | 6 | 0 | 7.6082 | 32.3030 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 5000 | 40 | 0.9768 | 1.4160 | 1.7718 | 698.5069 | 12.9189 | 6 | 6 | 0 | 7.6082 | 32.3030 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 5000 | 80 | 0.9913 | 2.3458 | 2.9490 | 421.6642 | 7.7984 | 6 | 6 | 0 | 7.6082 | 32.3030 |
| fiqa-768-bge-base-en-v1.5 | 57638 | 5000 | 160 | 0.9956 | 3.9048 | 5.0223 | 249.6380 | 4.6848 | 6 | 6 | 0 | 7.6082 | 32.3030 |
| sift-128-euclidean | 1000000 | - | exact | 1.0000 | 34.1689 | 35.2031 | 29.0636 | 1.0000 | 9 | 5 | 40000 | 126.7200 | 288.6460 |
| sift-128-euclidean | 1000000 | 20000 | 20 | 0.9012 | 1.6767 | 1.7619 | 596.1964 | 20.3791 | 9 | 5 | 40000 | 126.7200 | 288.6460 |
| sift-128-euclidean | 1000000 | 20000 | 40 | 0.9611 | 1.8577 | 1.9838 | 540.8806 | 18.3931 | 9 | 5 | 40000 | 126.7200 | 288.6460 |
| sift-128-euclidean | 1000000 | 20000 | 80 | 0.9848 | 2.1916 | 2.3927 | 457.1940 | 15.5910 | 9 | 5 | 40000 | 126.7200 | 288.6460 |
| sift-128-euclidean | 1000000 | 20000 | 160 | 0.9962 | 2.7493 | 3.0763 | 369.4172 | 12.4285 | 9 | 5 | 40000 | 126.7200 | 288.6460 |
| sift-128-euclidean | 1000000 | 10000 | 20 | 0.9023 | 0.4160 | 0.5348 | 2431.5419 | 82.1368 | 9 | 9 | 0 | 132.0000 | 267.6605 |
| sift-128-euclidean | 1000000 | 10000 | 40 | 0.9615 | 0.7056 | 0.9816 | 1400.9144 | 48.4236 | 9 | 9 | 0 | 132.0000 | 267.6605 |
| sift-128-euclidean | 1000000 | 10000 | 80 | 0.9857 | 1.1126 | 1.4137 | 904.9914 | 30.7102 | 9 | 9 | 0 | 132.0000 | 267.6605 |
| sift-128-euclidean | 1000000 | 10000 | 160 | 0.9964 | 1.8955 | 2.3700 | 533.8554 | 18.0267 | 9 | 9 | 0 | 132.0000 | 267.6605 |
| sift-128-euclidean | 1000000 | 5000 | 20 | 0.9042 | 0.4485 | 0.6194 | 2179.3262 | 76.1779 | 9 | 9 | 0 | 132.0000 | 278.8922 |
| sift-128-euclidean | 1000000 | 5000 | 40 | 0.9621 | 0.6517 | 0.8188 | 1546.0019 | 52.4332 | 9 | 9 | 0 | 132.0000 | 278.8922 |
| sift-128-euclidean | 1000000 | 5000 | 80 | 0.9854 | 1.1211 | 1.4941 | 899.3047 | 30.4785 | 9 | 9 | 0 | 132.0000 | 278.8922 |
| sift-128-euclidean | 1000000 | 5000 | 160 | 0.9960 | 1.8499 | 2.2629 | 553.0431 | 18.4709 | 9 | 9 | 0 | 132.0000 | 278.8922 |

## Notes

- Each dataset is written to one DurableCollection in batches of 1,000; flushes and compactions (with graph builds) are in 'write s'. The collection is then reopened for each row. The page cache is warm.
- exact = the same collection reopened with graphs off. speedup = exact p50 / p50, measured in this run (lesson L20).
- Search visits every segment: graph segments with HNSW, smaller segments and the memtable exactly. 'exact rows' = rows outside graphs.
- recall@k (ties) uses the ann-benchmarks rule (1e-3 slack); ground truth is the dataset's file when all rows are indexed, otherwise a double-precision brute force.

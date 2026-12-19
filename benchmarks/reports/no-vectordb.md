# When a vector database is not needed

Generated: 2026-12-19T04:54:09.173132Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- dataset: sift-128-euclidean
- k: 10
- queries: 1000
- warmup queries: 200
- threads: 1
- HNSW M, efConstruction (all graphs): 16, 100

## Results

| rows | option | setting | recall@10 (ties) | p50 ms | p95 ms | load or build s | data and index MB | process MB |
|---|---|---|---|---|---|---|---|---|
| 10000 | numpy exact | - | 1.0000 | 0.1457 | 0.2003 | 0.0013 | 5.1600 | - |
| 10000 | faiss flat | - | 1.0000 | 0.1228 | 0.1283 | 0.0072 | 5.1200 | - |
| 10000 | faiss hnsw | efSearch 40 | 0.9885 | 0.0279 | 0.0320 | 0.5580 | 6.5604 | - |
| 10000 | faiss hnsw | efSearch 100 | 0.9993 | 0.0670 | 0.0738 | 0.5580 | 6.5604 | - |
| 10000 | java array exact | - | 1.0000 | 0.3643 | 0.4625 | 0.0771 | 5.1200 | - |
| 10000 | core library exact | - | 1.0000 | 0.3355 | 0.3478 | 1.6467 | 7.4545 | - |
| 10000 | core library hnsw | efSearch 40 | 0.9863 | 0.0493 | 0.1295 | 1.6467 | 7.4545 | - |
| 10000 | core library hnsw | efSearch 100 | 0.9947 | 0.0861 | 0.1023 | 1.6467 | 7.4545 | - |
| 10000 | http service | efSearch 100 | 0.9947 | 1.0052 | 1.5670 | 2.6759 | 7.4545 | 468.3281 |
| 100000 | numpy exact | - | 1.0000 | 2.1703 | 3.8993 | 0.0186 | 51.6000 | - |
| 100000 | faiss flat | - | 1.0000 | 1.2453 | 1.4872 | 0.0038 | 51.2000 | - |
| 100000 | faiss hnsw | efSearch 40 | 0.9604 | 0.0752 | 0.1324 | 11.5674 | 65.6333 | - |
| 100000 | faiss hnsw | efSearch 100 | 0.9940 | 0.1670 | 0.2251 | 11.5674 | 65.6333 | - |
| 100000 | java array exact | - | 1.0000 | 3.5689 | 4.3060 | 0.1138 | 51.2000 | - |
| 100000 | core library exact | - | 1.0000 | 3.7436 | 6.0194 | 14.6047 | 74.9010 | - |
| 100000 | core library hnsw | efSearch 40 | 0.9801 | 0.2477 | 0.4160 | 14.6047 | 74.9010 | - |
| 100000 | core library hnsw | efSearch 100 | 0.9977 | 0.4643 | 0.7561 | 14.6047 | 74.9010 | - |
| 100000 | http service | efSearch 100 | 0.9977 | 1.7554 | 3.0420 | 3.6929 | 74.9010 | 502.2344 |
| 1000000 | numpy exact | - | 1.0000 | 16.7645 | 24.0728 | 1.0071 | 516.0000 | - |
| 1000000 | faiss flat | - | 1.0000 | 12.5527 | 21.5896 | 0.5789 | 512.0000 | - |
| 1000000 | faiss hnsw | efSearch 40 | 0.9095 | 0.0959 | 0.1620 | 274.7358 | 656.2584 | - |
| 1000000 | faiss hnsw | efSearch 100 | 0.9742 | 0.2157 | 0.3121 | 274.7358 | 656.2584 | - |
| 1000000 | java array exact | - | 1.0000 | 37.0549 | 43.8377 | 4.0464 | 512.0000 | - |
| 1000000 | core library exact | - | 1.0000 | 33.0251 | 43.3388 | 382.1028 | 753.7323 | - |
| 1000000 | core library hnsw | efSearch 40 | 0.9618 | 1.3189 | 1.7344 | 382.1028 | 753.7323 | - |
| 1000000 | core library hnsw | efSearch 100 | 0.9912 | 2.5468 | 3.8451 | 382.1028 | 753.7323 | - |
| 1000000 | http service | efSearch 100 | 0.9912 | 2.5300 | 3.5857 | 3.6848 | 753.7323 | 1010.4688 |

## Notes

- All options search the same first N rows of the dataset, one query at a time on one thread (BLAS and OpenMP threads set to 1), in this one run.
- recall@k (ties): ann-benchmarks rule, against a double-precision brute force over the same rows.
- 'load or build s': NumPy = norms of the rows; FAISS = add (and graph build); Java array = upsert; core library = write with flushes and background merges (graph builds included); HTTP service = start of the server JAR on the written collection until it is ready.
- 'data and index MB': the vectors and the index in memory (NumPy, FAISS, Java array), or the collection files on disk (core library, HTTP service). 'process MB' = resident memory of the server process after the queries.

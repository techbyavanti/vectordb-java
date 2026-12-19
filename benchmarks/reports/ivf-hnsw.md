# Graph (HNSW) against clustering (IVF)

Generated: 2026-12-19T00:52:30.526313Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: all
- HNSW M, efConstruction: 16, 100
- minRows (both indexes): 5000
- IVF lists per segment: round(sqrt(rows))
- memtable limit: 10000

## Results

| dataset | rows | index | setting | recall@10 (ties) | p50 ms | p95 ms | speedup | segments | indexed segments | exact rows | lists | index MB | write s | index build s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | exact | - | 1.0000 | 30.7057 | 35.6695 | 1.0000 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 10 | 0.8130 | 0.3319 | 0.6217 | 92.5218 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 20 | 0.9016 | 0.6165 | 1.5845 | 49.8030 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 40 | 0.9613 | 1.2047 | 1.7594 | 25.4889 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 80 | 0.9859 | 1.6504 | 2.5223 | 18.6048 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 160 | 0.9964 | 3.1614 | 4.5596 | 9.7128 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | HNSW efSearch | 320 | 0.9990 | 5.8649 | 9.7028 | 5.2355 | 9 | 9 | 0 | 0 | 132.0000 | 340.8851 | 301.6256 |
| sift-128-euclidean | 1000000 | IVF nprobe | 1 | 0.4182 | 0.1936 | 0.2517 | 158.5832 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 2 | 0.5911 | 0.2880 | 0.3874 | 106.6169 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 4 | 0.7468 | 0.4804 | 0.6282 | 63.9202 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 8 | 0.8739 | 0.8593 | 1.0971 | 35.7337 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 16 | 0.9549 | 1.5132 | 1.7996 | 20.2918 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 32 | 0.9880 | 2.9049 | 4.0765 | 10.5704 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 64 | 0.9983 | 5.3584 | 5.9812 | 5.7304 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| sift-128-euclidean | 1000000 | IVF nprobe | 128 | 1.0000 | 9.8144 | 11.3200 | 3.1286 | 9 | 9 | 0 | 2332 | 1.2034 | 314.3428 | 275.0833 |
| glove-100-angular | 1183514 | exact | - | 1.0000 | 34.6030 | 35.5545 | 1.0000 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 10 | 0.6111 | 0.6060 | 0.8550 | 57.1045 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 20 | 0.7260 | 0.7232 | 1.1511 | 47.8493 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 40 | 0.8214 | 1.6997 | 2.5833 | 20.3587 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 80 | 0.8816 | 2.7483 | 3.9800 | 12.5907 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 160 | 0.9270 | 5.0432 | 6.4392 | 6.8613 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | HNSW efSearch | 320 | 0.9625 | 9.0309 | 11.6428 | 3.8316 | 7 | 7 | 0 | 0 | 156.2238 | 618.2743 | 582.5429 |
| glove-100-angular | 1183514 | IVF nprobe | 1 | 0.4761 | 0.2490 | 0.3543 | 138.9677 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 2 | 0.6145 | 0.3342 | 0.4595 | 103.5372 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 4 | 0.7252 | 0.5374 | 0.6705 | 64.3926 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 8 | 0.8126 | 0.9271 | 1.1608 | 37.3229 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 16 | 0.8808 | 1.6675 | 2.3790 | 20.7509 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 32 | 0.9382 | 3.0418 | 3.5051 | 11.3758 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 64 | 0.9714 | 5.7797 | 6.7075 | 5.9870 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| glove-100-angular | 1183514 | IVF nprobe | 128 | 0.9902 | 11.2301 | 12.4331 | 3.0813 | 7 | 7 | 0 | 2594 | 1.0480 | 317.6686 | 281.9372 |
| fiqa-768-bge-base-en-v1.5 | 57638 | exact | - | 1.0000 | 9.7613 | 10.1310 | 1.0000 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 10 | 0.8827 | 0.7080 | 0.9546 | 13.7863 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 20 | 0.9411 | 1.0868 | 1.4534 | 8.9814 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 40 | 0.9768 | 1.8235 | 2.7288 | 5.3532 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 80 | 0.9913 | 3.0933 | 4.2937 | 3.1556 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 160 | 0.9956 | 5.1610 | 7.3510 | 1.8913 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | HNSW efSearch | 320 | 0.9985 | 8.7847 | 12.9506 | 1.1112 | 6 | 6 | 0 | 0 | 7.6082 | 17.8677 | 15.0845 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 1 | 0.5300 | 0.2563 | 0.3644 | 38.0866 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 2 | 0.7123 | 0.3699 | 0.4317 | 26.3907 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 4 | 0.8554 | 0.5860 | 0.6954 | 16.6586 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 8 | 0.9367 | 0.9948 | 1.1936 | 9.8119 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 16 | 0.9773 | 1.8175 | 2.1448 | 5.3706 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 32 | 0.9955 | 3.5601 | 3.9615 | 2.7418 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 64 | 0.9998 | 6.9423 | 7.2692 | 1.4061 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |
| fiqa-768-bge-base-en-v1.5 | 57638 | IVF nprobe | 128 | 1.0000 | 10.0645 | 10.9404 | 0.9699 | 6 | 6 | 0 | 587 | 1.8057 | 25.9281 | 23.1449 |

## Notes

- Each dataset is written three times in batches of 1,000, with flushes and background merges: without an index, with HNSW, and with IVF. 'write s' waits for every merge; 'index build s' = write s - write s without an index.
- exact = the HNSW collection reopened with graphs off. speedup = exact p50 / p50, in this run (lesson L20). The page cache is warm.
- 'index MB' = level-0 graph slots (HNSW) or centroids and list starts (IVF), in the segment files. IVF keeps the rows in list order, so it needs no other per-row data.
- recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).

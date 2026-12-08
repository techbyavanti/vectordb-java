# Filtered search on HNSW segments

Generated: 2026-12-07T21:12:35.133279Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED]

## Parameters

- dataset: sift-128-euclidean
- k: 10
- queries: 300
- warmup queries: 50
- efSearch: 100
- minRows (smallest graph segment): 20000
- filter sample rows per segment: 256

## Results

| dataset | rows | filter keeps % | strategy | recall@10 | p50 ms | p95 ms |
|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | 1 | AUTO | 1.0000 | 72.5732 | 78.8046 |
| sift-128-euclidean | 1000000 | 1 | EXACT | 1.0000 | 72.6565 | 79.1915 |
| sift-128-euclidean | 1000000 | 1 | IN_GRAPH | 1.0000 | 117.8738 | 143.9088 |
| sift-128-euclidean | 1000000 | 1 | POST_FILTER | 1.0000 | 64.6532 | 75.5331 |
| sift-128-euclidean | 1000000 | 2 | AUTO | 1.0000 | 70.7978 | 76.3331 |
| sift-128-euclidean | 1000000 | 2 | EXACT | 1.0000 | 70.6344 | 72.7849 |
| sift-128-euclidean | 1000000 | 2 | IN_GRAPH | 1.0000 | 66.9472 | 93.0176 |
| sift-128-euclidean | 1000000 | 2 | POST_FILTER | 0.9987 | 22.8448 | 62.2136 |
| sift-128-euclidean | 1000000 | 5 | AUTO | 0.9993 | 35.6405 | 45.2892 |
| sift-128-euclidean | 1000000 | 5 | EXACT | 1.0000 | 69.4106 | 71.9309 |
| sift-128-euclidean | 1000000 | 5 | IN_GRAPH | 0.9993 | 36.2609 | 45.1978 |
| sift-128-euclidean | 1000000 | 5 | POST_FILTER | 0.9877 | 15.0291 | 59.9284 |
| sift-128-euclidean | 1000000 | 10 | AUTO | 0.9997 | 22.7111 | 28.6665 |
| sift-128-euclidean | 1000000 | 10 | EXACT | 1.0000 | 68.5635 | 69.7315 |
| sift-128-euclidean | 1000000 | 10 | IN_GRAPH | 0.9997 | 23.2114 | 29.3665 |
| sift-128-euclidean | 1000000 | 10 | POST_FILTER | 0.9763 | 7.1367 | 54.2225 |
| sift-128-euclidean | 1000000 | 20 | AUTO | 0.9987 | 15.0570 | 21.3553 |
| sift-128-euclidean | 1000000 | 20 | EXACT | 1.0000 | 68.5765 | 70.3793 |
| sift-128-euclidean | 1000000 | 20 | IN_GRAPH | 0.9987 | 15.7428 | 21.4503 |
| sift-128-euclidean | 1000000 | 20 | POST_FILTER | 0.9777 | 6.2638 | 49.9403 |
| sift-128-euclidean | 1000000 | 50 | AUTO | 0.9957 | 9.3185 | 14.1603 |
| sift-128-euclidean | 1000000 | 50 | EXACT | 1.0000 | 68.3504 | 70.0079 |
| sift-128-euclidean | 1000000 | 50 | IN_GRAPH | 0.9957 | 9.2011 | 13.1764 |
| sift-128-euclidean | 1000000 | 50 | POST_FILTER | 0.9887 | 5.9360 | 11.6580 |
| sift-128-euclidean | 1000000 | 90 | AUTO | 0.9930 | 7.2000 | 10.2810 |
| sift-128-euclidean | 1000000 | 90 | EXACT | 1.0000 | 68.7533 | 76.7774 |
| sift-128-euclidean | 1000000 | 90 | IN_GRAPH | 0.9930 | 7.0832 | 9.0467 |
| sift-128-euclidean | 1000000 | 90 | POST_FILTER | 0.9923 | 5.7998 | 7.1381 |

## Notes

- Metadata bucket = row % 100; the filter bucket < p keeps p% of the rows and does not depend on the vectors.
- Reference: exact filtered search on the same collection (graphs off), in this run. recall@k counts a hit when it is in the exact top k or its score is at least the exact k-th score (ties).
- Strategies apply to graph segments only; smaller segments and the memtable are always scanned exactly.

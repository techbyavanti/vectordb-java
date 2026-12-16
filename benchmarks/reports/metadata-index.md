# Filtered search with a metadata index

Generated: 2026-12-14T23:15:42.931901Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- dataset: sift-128-euclidean
- rows: 1000000
- k: 10
- queries: 300
- warmup queries: 50
- efSearch: 100
- minRows (smallest graph segment): 5000
- open of the collection, with the index build of all segments (ms): 1478.989791

## Results

| filter keeps % | strategy | filter | recall@10 | p50 ms | p95 ms |
|---|---|---|---|---|---|
| 1 | EXACT | index | 1.0000 | 1.3264 | 3.2520 |
| 1 | EXACT | no index | 1.0000 | 36.0508 | 58.4219 |
| 1 | AUTO | index | 1.0000 | 1.3213 | 1.9121 |
| 1 | AUTO | no index | 1.0000 | 35.9082 | 45.7118 |
| 2 | EXACT | index | 1.0000 | 2.4855 | 3.5498 |
| 2 | EXACT | no index | 1.0000 | 32.7713 | 44.3354 |
| 2 | AUTO | index | 1.0000 | 2.5510 | 3.8775 |
| 2 | AUTO | no index | 1.0000 | 36.4898 | 47.4055 |
| 5 | EXACT | index | 1.0000 | 3.8609 | 6.9465 |
| 5 | EXACT | no index | 1.0000 | 31.4208 | 41.7017 |
| 5 | AUTO | index | 1.0000 | 6.1470 | 9.0743 |
| 5 | AUTO | no index | 0.9997 | 33.9621 | 49.3042 |
| 10 | EXACT | index | 1.0000 | 6.1487 | 9.0316 |
| 10 | EXACT | no index | 1.0000 | 31.1375 | 36.1445 |
| 10 | AUTO | index | 1.0000 | 9.9639 | 13.3401 |
| 10 | AUTO | no index | 0.9997 | 26.3395 | 39.0186 |
| 15 | EXACT | index | 1.0000 | 8.3782 | 11.7590 |
| 15 | EXACT | no index | 1.0000 | 30.9571 | 37.3152 |
| 15 | AUTO | index | 0.9993 | 10.9980 | 13.5032 |
| 15 | AUTO | no index | 0.9993 | 17.0473 | 26.4691 |
| 20 | EXACT | index | 1.0000 | 10.3513 | 16.0059 |
| 20 | EXACT | no index | 1.0000 | 30.9977 | 41.8690 |
| 20 | AUTO | index | 0.9990 | 8.5315 | 12.9754 |
| 20 | AUTO | no index | 0.9990 | 14.0644 | 22.9497 |
| 50 | EXACT | index | 1.0000 | 20.7408 | 27.8391 |
| 50 | EXACT | no index | 1.0000 | 31.0103 | 38.5834 |
| 50 | AUTO | index | 0.9957 | 4.7503 | 6.1098 |
| 50 | AUTO | no index | 0.9957 | 5.6664 | 8.9702 |
| 90 | EXACT | index | 1.0000 | 30.9626 | 33.0703 |
| 90 | EXACT | no index | 1.0000 | 30.4852 | 31.8654 |
| 90 | AUTO | index | 0.9923 | 3.5071 | 4.8283 |
| 90 | AUTO | no index | 0.9923 | 3.2665 | 6.9045 |

## Notes

- Metadata bucket = row % 100, an indexed field; the filter bucket < p keeps p% of the rows and does not depend on the vectors.
- index = Filters.lessThan, which the metadata index answers; no index = a lambda with the same result, which decodes the metadata of rows. Both run on the same collection, query by query in turn.
- Reference: EXACT without the index. recall@k counts a hit when it is in the exact top k or its score is at least the exact k-th score (ties).

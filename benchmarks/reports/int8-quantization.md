# Int8 quantization with float32 rerank

Generated: 2026-12-08T21:23:53.030664Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 8192
- jvm_args: [-Xmx8g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- k: 10
- queries (max): 1000
- warmup queries: 200
- threads: 1
- row limit: 200000
- memtable limit: 10000

## Results

| dataset | rows | dim | storage | oversample | scan MB | disk MB | recall@10 | recall@10 (ties) | p50 ms | p95 ms | QPS | build s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 200000 | 128 | FLOAT32 | - | 102.4000 | 109.1137 | 0.9999 | 1.0000 | 6.1518 | 8.1808 | 153.8159 | 7.2587 |
| sift-128-euclidean | 200000 | 128 | INT8 | 0 | 25.6000 | 135.5199 | 0.9736 | 0.9736 | 4.6883 | 8.4114 | 183.7877 | 12.0824 |
| sift-128-euclidean | 200000 | 128 | INT8 | 1 | 25.6000 | 135.5199 | 0.9736 | 0.9736 | 4.4920 | 5.8192 | 213.0974 | 12.0824 |
| sift-128-euclidean | 200000 | 128 | INT8 | 2 | 25.6000 | 135.5199 | 1.0000 | 1.0000 | 4.5054 | 5.6653 | 214.5174 | 12.0824 |
| sift-128-euclidean | 200000 | 128 | INT8 | 4 | 25.6000 | 135.5199 | 1.0000 | 1.0000 | 4.6223 | 7.6350 | 191.6162 | 12.0824 |
| sift-128-euclidean | 200000 | 128 | INT8 | 8 | 25.6000 | 135.5199 | 1.0000 | 1.0000 | 4.6734 | 7.9075 | 182.4196 | 12.0824 |
| glove-100-angular | 200000 | 100 | FLOAT32 | - | 80.0000 | 86.7137 | 1.0000 | 1.0000 | 6.1818 | 6.4682 | 159.4597 | 5.3662 |
| glove-100-angular | 200000 | 100 | INT8 | 0 | 20.0000 | 107.5188 | 0.9476 | 0.9660 | 4.4211 | 4.6356 | 223.5977 | 6.8334 |
| glove-100-angular | 200000 | 100 | INT8 | 1 | 20.0000 | 107.5188 | 0.9476 | 0.9660 | 4.4299 | 5.5059 | 217.8998 | 6.8334 |
| glove-100-angular | 200000 | 100 | INT8 | 2 | 20.0000 | 107.5188 | 0.9980 | 0.9985 | 4.4405 | 4.6814 | 222.1492 | 6.8334 |
| glove-100-angular | 200000 | 100 | INT8 | 4 | 20.0000 | 107.5188 | 0.9991 | 0.9991 | 4.4666 | 4.6300 | 222.1580 | 6.8334 |
| glove-100-angular | 200000 | 100 | INT8 | 8 | 20.0000 | 107.5188 | 0.9998 | 0.9998 | 4.5067 | 5.5112 | 209.5770 | 6.8334 |

## Notes

- Each dataset is written to a DurableCollection (flushes and compactions included), then reopened; every segment is memory-mapped. The page cache is warm.
- oversample 0 = int8 scores only. oversample n = the int8 scan keeps k * n candidates, which are rescored with float32.
- Ground truth: independent double-precision brute force over the indexed rows. recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).
- scan MB = vector bytes that a search reads: float32 vectors or int8 codes.

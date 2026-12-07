# Int8 quantization with float32 rerank

Generated: 2026-12-07T00:15:24.671Z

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
- row limit: 200000
- memtable limit: 10000

## Results

| dataset | rows | dim | storage | oversample | scan MB | disk MB | recall@10 | recall@10 (ties) | p50 ms | p95 ms | QPS | build s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 200000 | 128 | FLOAT32 | - | 102.4000 | 109.1137 | 0.9999 | 1.0000 | 6.7984 | 6.9964 | 146.7465 | 3.6159 |
| sift-128-euclidean | 200000 | 128 | INT8 | 0 | 25.6000 | 135.5199 | 0.9894 | 0.9895 | 8.2884 | 8.6080 | 120.1316 | 3.8174 |
| sift-128-euclidean | 200000 | 128 | INT8 | 1 | 25.6000 | 135.5199 | 0.9894 | 0.9895 | 8.6338 | 8.9633 | 115.3641 | 3.8174 |
| sift-128-euclidean | 200000 | 128 | INT8 | 2 | 25.6000 | 135.5199 | 1.0000 | 1.0000 | 8.6538 | 8.8685 | 115.2785 | 3.8174 |
| sift-128-euclidean | 200000 | 128 | INT8 | 4 | 25.6000 | 135.5199 | 0.9999 | 1.0000 | 8.6961 | 8.9413 | 114.3421 | 3.8174 |
| sift-128-euclidean | 200000 | 128 | INT8 | 8 | 25.6000 | 135.5199 | 0.9999 | 1.0000 | 8.7650 | 9.0138 | 113.8042 | 3.8174 |
| glove-100-angular | 200000 | 100 | FLOAT32 | - | 80.0000 | 86.7137 | 1.0000 | 1.0000 | 5.0341 | 5.1485 | 197.0675 | 3.0178 |
| glove-100-angular | 200000 | 100 | INT8 | 0 | 20.0000 | 107.5188 | 0.9702 | 0.9857 | 6.8904 | 7.0653 | 144.3120 | 3.8914 |
| glove-100-angular | 200000 | 100 | INT8 | 1 | 20.0000 | 107.5188 | 0.9702 | 0.9857 | 6.9175 | 7.0840 | 144.2915 | 3.8914 |
| glove-100-angular | 200000 | 100 | INT8 | 2 | 20.0000 | 107.5188 | 0.9982 | 0.9983 | 6.9158 | 7.0003 | 144.6762 | 3.8914 |
| glove-100-angular | 200000 | 100 | INT8 | 4 | 20.0000 | 107.5188 | 0.9990 | 0.9990 | 6.8957 | 6.9945 | 144.3643 | 3.8914 |
| glove-100-angular | 200000 | 100 | INT8 | 8 | 20.0000 | 107.5188 | 0.9998 | 0.9998 | 6.9430 | 7.1621 | 143.4161 | 3.8914 |

## Notes

- Each dataset is written to a DurableCollection (flushes and compactions included), then reopened; every segment is memory-mapped. The page cache is warm.
- oversample 0 = int8 scores only. oversample n = the int8 scan keeps k * n candidates, which are rescored with float32.
- Ground truth: independent double-precision brute force over the indexed rows. recall@k (ties) uses the ann-benchmarks rule (1e-3 slack).
- scan MB = vector bytes that a search reads: float32 vectors or int8 codes.

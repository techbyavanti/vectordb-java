# Cold-read search: float32 and int8

Generated: 2026-12-07T18:52:05.979384Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED]

## Parameters

- k: 10
- queries: 30
- int8 oversample: 4
- memtable limit: 10000

## Results

| dataset | rows | dim | storage | disk MB | read MB/query | recall@10 | cold p50 ms | cold p95 ms | warm p50 ms | build s |
|---|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | 1000000 | 128 | FLOAT32 | 545.9260 | 517.9766 | 1.0000 | 549.3150 | 754.8277 | 68.5944 | 43.1799 |
| sift-128-euclidean | 1000000 | 128 | INT8 | 677.9356 | 137.7621 | 1.0000 | 195.4893 | 305.4983 | 85.7178 | 47.3116 |
| glove-100-angular | 1183514 | 100 | FLOAT32 | 513.7753 | 476.1329 | 1.0000 | 462.6152 | 583.9161 | 61.9026 | 37.1939 |
| glove-100-angular | 1183514 | 100 | INT8 | 636.8723 | 123.5266 | 1.0000 | 173.1453 | 257.0658 | 81.5044 | 46.3010 |

## Notes

- Cold: before each query, every segment file is dropped from the page cache with msync(MS_INVALIDATE), and mincore confirms that no page is left. The search then reads from the SSD. No root access is needed.
- read MB/query = segment bytes in the page cache after one cold query (mincore), so the bytes the search read from disk, rounded to pages. Read-ahead counts.
- Warm: the same queries again with the files in the page cache (after a warm-up pass).
- Ground truth: the dataset's file when all rows are indexed; otherwise an independent double-precision brute force.

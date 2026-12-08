# Write stalls: compactions inline and in the background

Generated: 2026-12-08T06:43:34.575457Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 12288
- jvm_args: [-Xmx12g, --enable-native-access=ALL-UNNAMED]

## Parameters

- dataset: sift-128-euclidean
- batch: 1000
- memtable limit: 10000
- HNSW: M 16, efConstruction 100, minRows 20000
- efSearch for recall: 80

## Results

| dataset | compaction | batches | upsert p50 ms | upsert p99 ms | upsert max ms | write s | total s | recall@10 (ties) | search p50 ms |
|---|---|---|---|---|---|---|---|---|---|
| sift-128-euclidean | BACKGROUND | 1000 | 19.4962 | 113.0768 | 552.1028 | 29.8671 | 601.5506 | 0.9848 | 4.7308 |
| sift-128-euclidean | INLINE | 1000 | 17.7845 | 18792.6755 | 380831.4600 | 628.3926 | 628.4099 | 0.9848 | 4.7640 |

## Notes

- upsert ms: the time of each upsert call of 1,000 records. A flush, and with INLINE the compactions and graph builds it makes due, run inside that call.
- write s: until the last upsert returns. total s: also the final flush and compact(), which waits for background merges, so both modes end with the same kind of layout.

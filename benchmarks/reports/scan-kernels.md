# Scan loops: scalar and Vector API, float32 and int8, round-robin

Generated: 2026-12-08T21:30:43.995334Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 6144
- jvm_args: [-Xmx6g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- rows: 100000
- rounds: 200
- warm-up rounds: 50

## Results

| dim | variant | median ms | p90 ms |
|---|---|---|---|
| 128 | float32 SCALAR | 6.1133 | 6.1436 |
| 128 | int8 SCALAR | 4.4848 | 4.5318 |
| 128 | float32 VECTORIZED | 2.8292 | 3.0191 |
| 128 | int8 VECTORIZED | 1.9582 | 1.9726 |
| 128 | float32 v0.3.0 | 5.9748 | 6.0206 |
| 128 | int8 v0.3.0 | 7.6029 | 7.6462 |
| 768 | float32 SCALAR | 64.8124 | 67.1485 |
| 768 | int8 SCALAR | 32.4624 | 33.3036 |
| 768 | float32 VECTORIZED | 18.2966 | 19.4495 |
| 768 | int8 VECTORIZED | 11.5050 | 11.8219 |
| 768 | float32 v0.3.0 | 64.2307 | 68.6044 |
| 768 | int8 v0.3.0 | 71.7582 | 73.8867 |

## Notes

- Each round runs every variant of one dimension once, in a fixed order, so load changes during the run affect all variants alike (lesson L30). One call scores all rows against one query (dot product). Vectors are random Gaussian, in memory-mapped segment files in the page cache.
- v0.3.0 rows: the loops of v0.3.0 over off-heap copies of the same data; they do not use a kernel set.
- dim 128, SCALAR: int8 is 1.36 times faster than float32; 1.70 times faster than the v0.3.0 int8 loop.
- dim 128, VECTORIZED: int8 is 1.44 times faster than float32; 3.88 times faster than the v0.3.0 int8 loop.
- dim 128: vectorized float32 is 2.16 times faster than scalar float32; scalar float32 takes 1.02 times the time of the v0.3.0 float32 loop.
- dim 768, SCALAR: int8 is 2.00 times faster than float32; 2.21 times faster than the v0.3.0 int8 loop.
- dim 768, VECTORIZED: int8 is 1.59 times faster than float32; 6.24 times faster than the v0.3.0 int8 loop.
- dim 768: vectorized float32 is 3.54 times faster than scalar float32; scalar float32 takes 1.01 times the time of the v0.3.0 float32 loop.

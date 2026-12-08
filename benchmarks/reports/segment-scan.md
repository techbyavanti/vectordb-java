# Segment scan: float32 and int8, scalar and Vector API kernels

Date: 2026-12-08. Machine: Apple M5, 16 GB, on battery with macOS Low Power Mode on. JVM: openjdk version "26.0.1" 2026-04-21. Bytecode target: Java 25.
Command: `java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench -f 3`
(JMH 1.37, average time, 3 forks, 3 warm-up and 5 measured iterations of 3 s each, `-Xmx4g --add-modules jdk.incubator.vector`).

Each operation computes the dot product of one query with all 100,000 rows. Vectors are random Gaussian. `float32` and `int8` read a memory-mapped segment file with the kernel set of the `kernels` column (ADR-0010). The `v0.3.0` rows run the loops of v0.3.0 over off-heap copies of the same data; they do not use a kernel set, so the two rows for each are the same loop.

| Benchmark | Dim | Kernels | ms/op |
|---|---|---|---|
| float32 | 128 | SCALAR | 3.108 ± 0.041 (*) |
| float32 | 128 | VECTORIZED | 1.502 ± 0.037 (*) |
| float32 | 768 | SCALAR | 65.333 ± 0.894 |
| float32 | 768 | VECTORIZED | 17.814 ± 0.229 |
| float32 v0.3.0 | 128 | — | 6.063 ± 0.033 |
| float32 v0.3.0 | 768 | — | 65.557 ± 1.225 |
| int8 | 128 | SCALAR | 4.329 ± 0.044 |
| int8 | 128 | VECTORIZED | 1.993 ± 0.029 |
| int8 | 768 | SCALAR | 33.084 ± 1.339 |
| int8 | 768 | VECTORIZED | 11.743 ± 0.525 |
| int8 v0.3.0 | 128 | — | 7.653 ± 0.035 |
| int8 v0.3.0 | 768 | — | 72.182 ± 0.746 |

(*) These two benchmarks ran first, before other programs (a virtual machine and an IDE) started to use several cores. All later benchmarks ran about 2 times slower. Separate runs with 3 forks on a machine without that load gave 3.072 ± 0.024 ms for the scalar kernel and 3.076 ± 0.012 ms for the v0.3.0 loop at 128 dimensions (lesson L30). So compare the starred rows only with each other.

Results:

- In each kernel set, the int8 scan is faster than the float32 scan: 33.1 against 65.3 ms (scalar) and 11.7 against 17.8 ms (Vector API) at 768 dimensions. At 128 dimensions, the round-robin report gives 1.36 times (scalar) and 1.44 times (Vector API).
- The Vector API int8 scan is 3.8 times (128) and 6.1 times (768) faster than the v0.3.0 int8 loop.
- The Vector API float32 scan is 3.7 times faster than the scalar one at 768 dimensions.
- The scalar float32 kernel costs the same as the v0.3.0 loop (65.3 against 65.6 ms at 768 dimensions).

Because load changed during this run, `benchmarks/reports/scan-kernels.md` measures the same scans round-robin in one JVM. Each round runs every variant once. That report gives the numbers in ADR-0010.

All files are in the page cache. A cold read from disk is in `benchmarks/reports/cold-read.md`.

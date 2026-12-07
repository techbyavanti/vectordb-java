# Segment scan: memory-mapped float32 and int8 compared with a heap array

Date: 2026-12-06. Machine: Apple M5, 16 GB. JVM: openjdk version "26.0.1" 2026-04-21. Bytecode target: Java 25.
Command: `java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench`
(JMH 1.37, average time, 3 warm-up and 5 measured iterations of 3 s, 1 fork, `-Xmx4g`).

Each operation computes the dot product of one query with all 100,000 rows. Vectors are random Gaussian.

| Rows | Dim | Heap `float[]` (ms/op) | Mapped float32 (ms/op) | Mapped int8 codes (ms/op) |
|---|---|---|---|---|
| 100,000 | 128 | 3.208 ± 0.129 | 3.087 ± 0.093 | 3.934 ± 0.066 |
| 100,000 | 768 | 34.013 ± 0.673 | 32.411 ± 0.959 | 36.301 ± 1.050 |
| 1,000,000 | 128 | 63.419 ± 9.506 | 60.477 ± 6.322 | 78.217 ± 17.675 |

The 1,000,000-row row was measured on 2026-12-07 with `-p rows=1000000 -p dim=128 -wi 2 -i 3 -r 3s`, while
a virtual machine used about half of one CPU and 11.9 GB of swap was in use. Compare it only with its own
columns: the scan is limited by memory bandwidth, so other load slows all three.

Results:

- Reading float32 vectors in place from a memory-mapped segment costs the same as reading a heap array. This
  also holds at 1,000,000 rows (512 MB).
- The int8 scan reads 4 times fewer bytes, but it is 27% slower at 128 dimensions and 12% slower at
  768 dimensions. The data is in memory, so the scan is limited by computation, not by memory traffic,
  and the int8 loop converts each byte to a float before the multiply.
- Two changes to the int8 loop were measured and rejected (128 dimensions): four independent sums,
  4.373 ± 0.279 ms; a bulk copy of each row's codes to a `byte[]` first, 4.299 ± 0.207 ms. Both are slower
  than the simple loop.

All loops are scalar (no Vector API, ADR-0007). The file is in the page cache in all runs; a cold
read from disk is not measured here.

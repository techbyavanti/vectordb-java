# Segment scan: memory-mapped MemorySegment compared with a heap array

Date: 2026-12-06. Machine: Apple M5, 16 GB. JVM: openjdk version "26.0.1" 2026-04-21. Bytecode target: Java 25.
Command: `java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench`
(JMH 1.37, average time, 3 warm-up and 5 measured iterations of 3 s, 1 fork, `-Xmx4g`).

Each operation computes the dot product of one query with all 100,000 rows. Vectors are random Gaussian.

| Rows | Dim | Heap `float[]` (ms/op) | Mapped segment (ms/op) |
|---|---|---|---|
| 100,000 | 128 | 3.068 ± 0.056 | 3.013 ± 0.055 |
| 100,000 | 768 | 32.220 ± 0.368 | 31.274 ± 1.009 |

Result: reading vectors in place from a memory-mapped segment costs the same as reading a heap array.
Both loops are scalar (no Vector API, ADR-0007). The file is in the page cache in both runs; a cold
read from disk costs more and is not measured here.

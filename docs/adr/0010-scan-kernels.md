# ADR-0010: Scan kernels: integer int8 products and an optional Vector API path

Status: Accepted
Date: 2026-12-08

## Context

Every vector search spends most of its time in a few inner loops: the dot product of a query with a float32 row, the squared distance between two rows during a graph build, and the int8 scan (ADR-0005).

The scalar int8 loop multiplied each byte by a float weight. It was 12% to 27% slower than the float32 loop when the data was in memory. So int8 storage helped only when the vectors did not fit in the page cache.

Java has two ways to make these loops faster:
- **Integer arithmetic.** Integer products can replace the float products.
- **The Vector API (`jdk.incubator.vector`).** It gives explicit SIMD. It is still an incubator module in JDK 25 and 26, so it needs `--add-modules jdk.incubator.vector` at compile time and at run time.

Plan Phase 4 item 4 requires an int8 scan that is faster than the float32 scan on warm data, with unchanged results.

## Open-source designs compared

Sources read on GitHub on 2026-12-08:
- Lucene: `PanamaVectorUtilSupport.java` (in `lucene/core/src/java25`), `VectorizationProvider.java`, and `DefaultVectorUtilSupport.java`.
- Qdrant: `lib/quantization/src/encoded_vectors_u8.rs`.
- FAISS: `faiss/impl/ScalarQuantizer.cpp`.
- JVector: the repository README.

The FAISS and Qdrant SIMD kernel bodies were not read. The table states only what these files show.

| Topic | Lucene | Qdrant | FAISS | JVector | This project |
|---|---|---|---|---|---|
| SIMD source | Vector API in a separate source set for each JDK (`src/java25`) | Rust intrinsics: SSE, AVX, AVX-VNNI, AVX-512 VNNI, NEON | C++ SIMD, dispatched AVX-512 → AVX2 → scalar | Native library (Java 22+), Vector API, or scalar | Vector API in one class (`PanamaKernels`), scalar otherwise |
| Selection | `VectorizationProvider`: checks that the VM is HotSpot, that C2 is on, and that the module `jdk.incubator.vector` is readable; loads the Panama class by name; otherwise logs a message and uses the scalar version | Checks CPU features at run time | Checks the CPU level | System property, or automatic with a fallback | `KernelLoader`: checks that the module is readable; loads the class by name; otherwise logs one message and uses the scalar version |
| Float dot product | 4 accumulators, `fma` when fast, then a scalar tail | Not read | Not read | Not read | 2 accumulators with `fma` (measured as enough on a 128-bit CPU), then a scalar tail |
| 8-bit dot product | Bytes widened to shorts (512-bit) or to ints (256-bit and 128-bit), integer sums; signed and unsigned versions | The query is encoded to u8 in the same range; integer dot product; `score = multiplier * dot + query offset + vector offset` | Not read | Not read | Unsigned codes centered (`code - 128`, an XOR); query widened to shorts once per query; two products added in shorts, then widened to ints |
| Range of the codes | One range for all dimensions | One range for all dimensions | Per dimension (`QT_8bit`) or one range | — | Per dimension (ADR-0005), folded into the query weights |

Our design follows Lucene for the Vector API selection and the class layout. It follows Lucene and Qdrant in rounding the query to 8 bits, so that the scan multiplies integers. Two parts are our own:
- **Per-dimension ranges.** They stay in the design: the ranges go into the float query weights before the weights are rounded, so the codes need no correction term per vector.
- **Short pair sums.** The 128-bit int8 loop adds two products in 16 bits. A signed product is at most 127 × 128 = 16,256 in magnitude, so two of them fit in a short. The sum is then widened to ints only once per pair.

## Decision

1. **One interface for the inner loops.** `VectorKernels` (package `dev.vectordb.vectorization`) has four operations:
   - the dot product of two float ranges;
   - the squared distance of two float ranges;
   - the dot product of a float query with little-endian floats in a `MemorySegment`;
   - the exact integer dot product of a `ByteQuery` with unsigned codes in a `MemorySegment`.

   `Segment`, `VectorMath` (the memtable), and `NewSegment` (graph builds) use it. A new loop goes into the interface, not into its callers.
2. **Two implementations.**
   - `ScalarKernels` uses plain loops. The float loops add in index order, as before.
   - `PanamaKernels` uses the Vector API. The float loops use the preferred vector width with two `fma` accumulators. The int8 loop uses 128-bit vectors, which every x86-64 and ARM64 CPU has.
   - Integer results are exact in both implementations. Float results can differ in the last bits, because the vectorized loops add in another order.
3. **Selection.**
   - `VectorKernels.best()` is `PanamaKernels` when the JVM can read `jdk.incubator.vector`. Otherwise it is `ScalarKernels`, and the JVM logs one message that names the flag.
   - Only `PanamaKernels` imports the module, and nothing refers to that class by type. An ArchUnit rule checks both points.
   - `Segment.open(file, id, kernels)` lets a benchmark choose the set.
4. **Int8 scoring with integers (ADR-0005).**
   - For each segment, `prepareInt8` folds the decoding into float weights `w_j = q_j * step_j`.
   - The weights are rounded to signed bytes with one scale `s = max|w_j| / 127` (`Int8Query`).
   - A row's dot product is `c + s * sum(round(w_j / s) * code_j)`. The sum is an exact integer. It cannot overflow below about 66,000 dimensions (`127 * 255 * dim < 2^31`).
   - `ByteQuery` also keeps the weights as shorts, so that the vectorized loop does not widen them in each row (lesson L29).
5. **Run time.**
   - `scripts/run.sh`, the Docker image, the benchmarks, the load test, and all Maven tests start the JVM with `--add-modules jdk.incubator.vector`. The Temurin 25 JRE image contains the module.
   - `scripts/test.sh` runs the core checks with and without the module.
   - The core compiles with the module and with `-Xlint:-incubating` (ADR-0007 decision 5).

## Measured result

Report: `benchmarks/reports/scan-kernels.md`.
- **Machine and data:** Apple M5 (128-bit NEON); 100,000 random Gaussian rows in memory-mapped segment files in the page cache.
- **Method:** one query scores all rows. The report ran 200 rounds after 50 warm-up rounds. Every round ran each variant once, so load changes affected all variants alike (lesson L30).

| Dim | Kernels | float32 (ms) | int8 (ms) | int8 faster than float32 |
|---|---|---|---|---|
| 128 | Scalar | 6.11 | 4.48 | 1.36 times |
| 128 | Vector API | 2.83 | 1.96 | 1.44 times |
| 768 | Scalar | 64.81 | 32.46 | 2.00 times |
| 768 | Vector API | 18.30 | 11.51 | 1.59 times |

The v0.3.0 loops ran over off-heap copies of the same data in the same rounds:

| Dim | v0.3.0 float32 (ms) | v0.3.0 int8 (ms) |
|---|---|---|
| 128 | 5.97 | 7.60 |
| 768 | 64.23 | 71.76 |

- The int8 scan is faster than the float32 scan with each kernel set. With the Vector API, it is 3.88 times (128 dimensions) and 6.24 times (768 dimensions) faster than the v0.3.0 int8 loop.
- The Vector API float32 scan is 2.16 times (128) and 3.54 times (768) faster than the scalar float32 scan.
- The scalar float32 kernel takes 1.01 to 1.02 times the time of the v0.3.0 float32 loop: no regression without the module.
- JMH (`SegmentScanBench`, 3 forks, `benchmarks/reports/segment-scan.md`) shows the same ratios.

End-to-end exact search, 200,000 rows, 1,000 queries (`benchmarks/reports/int8-quantization.md`, with the Vector API):

| Dataset | float32 recall@10 | int8, no rerank | int8, oversample 4 (default) | float32 p50 | int8 p50 (oversample 4) |
|---|---|---|---|---|---|
| SIFT (L2) | 0.9999 | 0.9736 | 1.0000 | 6.15 ms | 4.62 ms |
| GloVe (cosine) | 1.0000 | 0.9476 | 0.9991 | 6.18 ms | 4.47 ms |

- With the default rerank, recall@10 does not change: v0.3.0 had 0.9999 and 0.9990 on the same data.
- Without rerank, recall@10 is 1.6 and 2.3 points lower than in v0.3.0 (0.9894 and 0.9702), because the query is rounded to 8 bits.
- The scalar run of the same report gives the same recall for every row.

## Consequences

- Int8 storage is now faster than float32 storage both when the data is in memory and when it is read from disk (ADR-0005).
- The JVM prints `WARNING: Using incubator modules: jdk.incubator.vector` at start. The runbook explains it.
- Without the flag, the scalar kernels still make int8 1.36 to 2.00 times faster than scalar float32. Only the SIMD gain is lost.
- An incubator API can change between JDK releases. `VectorKernelsTest` compares both sets with a double-precision reference and checks exact integer results, including tails and the largest products.
- Int8 search with `oversample = 0` loses 1.6 to 2.3 points of recall@10. The default oversample of 4 removes the loss, so a caller that turns off rerank must accept it.
- The int8 loop uses 128-bit vectors on every CPU. A 256-bit or 512-bit version for x86 is possible, but it is not measured on this hardware.

## Alternatives considered

- **Vector API as a requirement.** It would make the core fail on a JVM without the flag. Rejected, as Lucene does.
- **Codes stored as signed bytes (`code - 128`).** It removes one XOR for each 16 bytes. In the scratch test it was 0.5 ms faster at 768 dimensions (10.87 against 11.41 ms), but it changes the segment format. Rejected for now.
- **Bytes widened directly to ints (the Lucene 128-bit shape).** 16.0 ms at 768 dimensions in the scratch test, against 11.4 ms with short pair sums. Rejected.
- **Four rows at a time.** It shares the query loads, but the helper method was not inlined: 101 ms at 768 dimensions. Rejected.
- **A 16-bit query.** It would keep more precision without rerank, but two products no longer fit in a short, and the scalar sum can overflow an int at 768 dimensions. Rejected. The rerank covers the loss.
- **A native library (JVector-style).** It needs a build for each platform and native access. Deferred: the Vector API reaches the target.

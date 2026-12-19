# ADR-0005: Vector quantization (int8 per-dimension scalar, product quantization, float32 rerank)

Status: Accepted
Date: 2026-12-07

## Context

A `float` uses 4 bytes per dimension. For 1,000,000 vectors of dimension 768, that is about 3 GB. Quantization stores each dimension in fewer bits. The goal is less memory traffic per query, with recall close to float32.

## Open-source designs compared

Sources read on GitHub and in the documentation on 2026-12-06: Lucene `ScalarQuantizer.java`; FAISS `ScalarQuantizer.h`, `ScalarQuantizer.cpp`, and `scalar_quantizer/training.cpp`; the Qdrant quantization guide.

| Topic | Lucene | FAISS | Qdrant | This project |
|---|---|---|---|---|
| Range scope | One range for all dimensions | Per dimension (`QT_8bit`, the default) or one range (`QT_8bit_uniform`) | Not stated in the guide | Per dimension |
| Range rule | Confidence interval from 0.9 to 1, applied in batches of 20 sampled vectors and averaged; an optional automatic search for the interval | `RS_quantiles`: clip a fraction `rs` of the values from each tail; also min-max, mean ± std, and an optimized grid | `quantile` (example: 0.99) | 0.1% and 99.9% quantiles of each dimension (`RS_quantiles`, `rs = 0.001`) |
| Sample | At most 25,000 vectors, reservoir sample with seed 42 | All training vectors | Not stated | At most 25,000 rows, reservoir sample with seed 42 (as Lucene) |
| Score | Integer arithmetic with a correction term per vector | Decode, then score | Query encoded to the same 8-bit range; integer dot product, then `multiplier * dot + query offset + vector offset` | Decoding folded into the query weights; the weights rounded to signed 8 bits with one scale; an integer dot product with the codes (ADR-0010) |
| Rerank | Not in the quantizer | Not in the quantizer | `rescore` with `oversampling` (example: 2.0); the originals are kept | Rescore the top `k * oversample` rows with float32; float32 vectors stay in the segment |

Why per dimension: one range for all dimensions wastes the 256 levels when dimensions have different ranges. The plan requires a test on such data.

Product quantization (Phase 7), read on GitHub on 2026-12-18: FAISS `faiss/impl/ProductQuantizer.h` and `.cpp` and `faiss/Clustering.h`; JVector `jvector-base/.../quantization/ProductQuantization.java`; Weaviate `entities/vectorindex/hnsw/pq_config.go`; Qdrant `lib/segment/src/types.rs` (`ProductQuantizationConfig`, `CompressionRatio`, `QuantizationSearchParams`).

| Topic | FAISS `ProductQuantizer` | JVector | Weaviate | Qdrant | This project |
|---|---|---|---|---|---|
| Sub-vectors | `M`, chosen by the user; `dim` must be a multiple of `M` | `M`, chosen by the user; sizes may differ by one | `segments`, default 0 (rule not read) | From the compression ratio: `x4`, `x8`, `x16`, `x32`, `x64` | `ceil(dim / 4)` by default (`PqOptions.subvectorDims`); sizes may differ by one, as JVector |
| Centroids per sub-vector | `2^nbits`, usually 256 | 256 (`DEFAULT_CLUSTERS`) | 256 (`DefaultPQCentroids`) | Not read | Up to 256 (one byte) |
| Training | k-means, 25 iterations (`ClusteringParameters`), at most 256 points per centroid | k-means, 6 iterations (`K_MEANS_ITERATIONS`), at most 128,000 vectors | k-means encoder, at most 100,000 vectors (`DefaultPQTrainingLimit`) | Not read | k-means, 6 iterations (JVector), at most 256 rows per centroid (FAISS) |
| Score | Distance table per query, one lookup per sub-vector | Partial-sum table per query | Not read | Not read | Table of partial scores per query and segment; one lookup per sub-vector and row (FAISS `IndexPQ`) |
| Rerank | Not in the quantizer | Rerank with full vectors in the graph search | `rescoreLimit` (default 256) | `rescore` with `oversampling` | Rescore the top `k * oversample` rows with float32, as int8 |

## Decision

1. **Scheme:** per-dimension scalar quantization to 8 bits (`byte`, read as unsigned), in `Int8Quantizer`.
   - For each segment, compute the 0.1% and 99.9% quantiles of each dimension over at most 25,000 rows (reservoir sample, fixed seed 42). Values outside this range are clipped.
   - `step_j = (hi_j - lo_j) / 255`. Encode: `code = round((x - lo_j) / step_j)`, clipped to 0..255. Decode: `lo_j + code * step_j`. A constant dimension has step 0, and it decodes exactly.
2. **Storage:** the codes are in the segment file, after the metadata: `lo[dim]`, `step[dim]`, the squared norm of each decoded vector (for L2), then the codes `uint8[rows * dim]`, aligned to 64 bytes. The float32 vectors stay in the same file, for rerank. Two header fields give the offsets; they are 0 in a segment without codes. The file checksum covers the codes. One file per segment keeps a flush or a compaction to one new file.
3. **Search:**
   - For each segment, the query is prepared once (`Int8Query`): weights `w_j = q_j * step_j` and the constant `c = sum(q_j * lo_j)`. The dot product with a decoded row is then `c + sum(w_j * code_j)`. L2 uses the stored decoded norm. No decode buffer is filled, and no float32 copy of a segment is built.
   - The weights are rounded to signed bytes with one scale `s = max|w_j| / 127`, as Lucene and Qdrant quantize the query. The scan computes `c + s * sum(round(w_j / s) * code_j)`, where the sum is an exact integer (ADR-0010). The rounding changes a score by at most `s / 2 * sum(code_j)`; a test checks this bound against the decoded vectors, and the float32 rerank removes the effect from the final scores.
   - The scan keeps the best `k * oversample` rows. These rows are rescored with their float32 vectors, and the best `k` are the result. `oversample = 0` turns rerank off.
   - The memtable is float32 and is always scored exactly.
4. **Scope:** a per-collection setting, `VectorStorage.FLOAT32`, `VectorStorage.INT8`, or `VectorStorage.PQ` (decision 8; core library only, because the HTTP API accepts `float32` and `int8`). It is stored in `collection.db` when the collection is created. An open with another value is refused, because a change needs a rebuild.
5. **Normalization:** for cosine collections, vectors are normalized before quantization.
6. **Memtable:** keeps float32 vectors. Quantization occurs at flush, and again at compaction (the merged rows get new ranges).
7. **Default oversample: 4.** On SIFT and GloVe (200,000 rows each), oversample 2 already meets the recall target (recall@10 1.000 and 0.998). Oversample 4 adds margin (0.9999 and 0.999) at no measurable latency cost (`benchmarks/reports/int8-quantization.md`).

8. **Product quantization** (Phase 7, `VectorStorage.PQ`, `PqOptions`, `ProductQuantizer`, `PqCodes`):
   - Each segment splits its vectors into `ceil(dim / subvectorDims)` sub-vectors (default 4 dimensions each: 32 bytes per row at 128 dimensions, 192 at 768). Each sub-vector gets a codebook of up to 256 centroids from k-means with L2 distance, on at most 256 sample rows per centroid, with 6 iterations (as JVector; FAISS uses 25). Each row stores one byte per sub-vector.
   - The merge thread writes the codes, not a flush: a codebook build on every 10,000-row flush would delay writes. The merge thread also rewrites each flushed segment of at least `PqOptions.minRows` rows (default 5,000) with codes, as it adds the indexes (ADR-0004 decision 2). A segment without codes is scanned with float32.
   - Storage: a section of the segment file behind header field 112 (0 in older files): the sub-vector count, the centroid count, the codebooks, and the codes, aligned to 64 bytes. The float32 vectors stay for the rerank.
   - Search: for each query and segment, a table of the partial scores of every centroid (dot products, or negative squared distances for L2), then the sum of one table entry per sub-vector for each row. A test checks that this equals the exact score of the decoded vector. The best `k * oversample` rows are rescored with float32, as for int8. `CodeScan` is the one scan interface for int8 and PQ codes, so the search code does not test the storage kind.
   - IVF lists (ADR-0004 decision 9) and PQ codes can be combined: the codes are computed after the rows are put in list order.

## Measured result

Report: `benchmarks/reports/int8-quantization.md` (200,000 rows, 1,000 queries, warm page cache, Vector API kernels of ADR-0010).

| Dataset | float32 recall@10 | int8, no rerank | int8, oversample 4 | float32 p50 | int8 p50 (oversample 4) |
|---|---|---|---|---|---|
| SIFT (L2) | 0.9999 | 0.9736 | 1.0000 | 6.15 ms | 4.62 ms |
| GloVe (cosine) | 1.0000 | 0.9476 | 0.9991 | 6.18 ms | 4.47 ms |

- Scanned vector data is 4 times smaller than float32 (a test checks the code size). Disk use is 1.24 times float32.
- With rerank, recall@10 is within 1 point of float32 exact. Without rerank, the 8-bit query costs 1.6 to 2.3 points against a float query (0.9894 and 0.9702, measured before the change).
- When the data is in memory, int8 search is 1.33 to 1.38 times faster than float32 search. The int8 scan loop itself is 1.36 to 2.00 times faster than the float32 loop with each kernel set (`benchmarks/reports/scan-kernels.md`, ADR-0010).

Cold reads: `benchmarks/reports/cold-read.md` (full datasets, 30 queries, measured with the v0.3.0 scalar loops, before ADR-0010). Before each query, every segment file is dropped from the page cache (`msync(MS_INVALIDATE)` on macOS), and `mincore` confirms that no page is left; the bytes in the cache after the query are the bytes read.

| Dataset | Storage | Read per query | Cold p50 | Cold p95 | Warm p50 |
|---|---|---|---|---|---|
| SIFT-1M | float32 | 518 MB | 549 ms | 755 ms | 69 ms |
| SIFT-1M | int8 | 138 MB | 195 ms | 305 ms | 86 ms |
| GloVe (1.18M) | float32 | 476 MB | 463 ms | 584 ms | 62 ms |
| GloVe (1.18M) | int8 | 124 MB | 173 ms | 257 ms | 82 ms |

- With cold reads, int8 is 2.7 to 2.8 times faster than float32 and reads 3.8 times fewer bytes (the codes, plus the float32 pages of the rerank candidates). Recall@10 was 1.000 for both on these 30 queries.
- So int8 is faster both cold and warm. Float32 stays the default, because it needs no rerank and uses 0.8 times the disk space. The storage setting stays per collection.

Product quantization: `benchmarks/reports/pq-quantization.md` (2026-12-18, `QuantizationReport --limit all`). Full datasets, exact search (no index), 1,000 queries after 200 warm-up queries, one thread, warm page cache, all three storages in one run. PQ with 4 dimensions per sub-vector; every segment had codes after the write.

| Dataset | Storage | Scan bytes per row | recall@10, codes only | recall@10, rerank 4 × k | recall@10, rerank 8 × k | p50 (rerank 4 × k) | Write with merges |
|---|---|---|---|---|---|---|---|
| SIFT-1M | float32 | 512 | 1.0000 | — | — | 30.91 ms | 39 s |
| SIFT-1M | int8 | 128 | 0.9715 | 1.0000 | 1.0000 | 22.57 ms | 37 s |
| SIFT-1M | PQ | 32 | 0.6928 | 0.9763 | 0.9964 | 29.95 ms | 233 s |
| GloVe-100 | float32 | 400 | 1.0000 | — | — | 31.88 ms | 58 s |
| GloVe-100 | int8 | 100 | 0.9594 | 0.9997 | 1.0000 | 25.44 ms | 45 s |
| GloVe-100 | PQ | 25 | 0.5308 | 0.8508 | 0.9398 | 26.31 ms | 221 s |
| FiQA-768 | float32 | 3,072 | 1.0000 | — | — | 11.35 ms | 5 s |
| FiQA-768 | int8 | 768 | 0.9862 | 1.0000 | 1.0000 | 7.07 ms | 8 s |
| FiQA-768 | PQ | 192 | 0.8292 | 0.9990 | 0.9999 | 18.20 ms | 85 s |

- PQ scans 4 times fewer bytes than int8 and 16 times fewer than float32, but its warm search was not faster: 1.33 times slower than int8 on SIFT-1M, about equal on GloVe-100, and 2.6 times slower on FiQA-768 (also slower than float32 there). A PQ row costs one table lookup per sub-vector, read as a byte and added in a scalar loop; the int8 scan is a SIMD integer dot product (ADR-0010).
- Recall: with the default rerank of 4 × k, PQ reached 0.976 on SIFT-1M and 0.999 on FiQA-768, but 0.851 on GloVe-100; 8 × k gave 0.996, 0.940, and 0.9999. Int8 with 4 × k reached 0.9997 to 1.0000 on all three.
- Build: the codebooks made the write 4 to 17 times longer than float32 (233 against 39 s on SIFT-1M), on the merge thread.
- Disk: 1.06 times float32 (579 against 546 MB on SIFT-1M); int8 is 1.24 times.
- Cold reads with PQ are not measured. PQ reads 4 times fewer code bytes than int8, so it can help when the codes must come from disk; the rerank still reads float32 rows.
- Which storage: int8 stays the recommended quantization. PQ fits collections whose codes must fit in a small memory, with a rerank of at least 8 × k, on data like SIFT-1M and FiQA-768; on data like GloVe-100 its recall is too low.

## Consequences

- Rerank reads float32 rows. With memory mapping, these reads are random. The benchmark reports this cost.
- Int8 helps when the vectors do not fit in memory (2.7 to 2.8 times faster cold), and also when they do (1.33 to 1.38 times faster warm).
- The scan multiplies the 8-bit query and the codes as integers (ADR-0010). Earlier loop changes that kept the float multiply (four sums; a bulk copy per row) were slower than the simple loop.
- Search with `oversample = 0` returns int8 scores of an 8-bit query, so its recall is lower than with a float query.
- A change of the storage setting needs a rebuild of the collection.
- Tests: the scores of the codes equal the scores of the decoded vectors; a changed code byte is detected; recall@10 with rerank is at least 0.99 for all three metrics on data whose dimension ranges differ by a factor of 10,000; and the benchmarks measure real datasets, warm and cold.

## Alternatives considered

- **One range for all dimensions (Lucene, Qdrant).** Simpler: the integer dot product needs only a correction term per vector. It loses precision when dimension ranges differ. Per-dimension ranges also give integer dot products, because the ranges are folded into the query weights before the weights are rounded (ADR-0010). Rejected.
- **Min and max ranges.** One outlier can use the full 8-bit range. Rejected.
- **Automatic interval search (Lucene `fromVectorsAutoInterval`).** It optimizes the score error of nearest neighbours, but it needs an O(n²) pass over 1,000 sampled vectors at each flush. Deferred.
- **Codes in a second file.** Two files per segment for each flush and compaction, and two checksums to keep consistent. Rejected.
- **Int8 only, no float32.** 4 times smaller on disk, but no rerank, so lower recall. Rejected.
- **PQ codes at every flush (as int8).** Every segment would have codes at once, but each flush would wait for 16 to 192 codebook builds. Rejected: the merge thread writes them.
- **25 k-means iterations for PQ (FAISS).** Estimated at about 10 s per 10,000-row segment with one kernel call per centroid comparison. Rejected for 6 iterations (JVector) and a plain loop for small sub-vectors.
- **4-bit PQ with SIMD table lookups (FAISS fast scan).** Faster scans, but 16 centroids per sub-vector and a register-sized table layout. Deferred.
- **Binary quantization (1 bit per dimension).** Recall drops sharply for many embedding models. Rejected for this version.
- **16-bit floats.** Only 2 times smaller. Possible later.

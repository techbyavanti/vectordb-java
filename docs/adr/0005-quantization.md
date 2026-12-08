# ADR-0005: Vector quantization (int8 per-dimension scalar, float32 rerank)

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
4. **Scope:** a per-collection setting, `VectorStorage.FLOAT32` or `VectorStorage.INT8`. It is stored in `collection.db` when the collection is created. An open with another value is refused, because a change needs a rebuild.
5. **Normalization:** for cosine collections, vectors are normalized before quantization.
6. **Memtable:** keeps float32 vectors. Quantization occurs at flush, and again at compaction (the merged rows get new ranges).
7. **Default oversample: 4.** On SIFT and GloVe (200,000 rows each), oversample 2 already meets the recall target (recall@10 1.000 and 0.998). Oversample 4 adds margin (0.9999 and 0.999) at no measurable latency cost (`benchmarks/reports/int8-quantization.md`).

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
- **Product quantization.** Smaller codes, but needs trained codebooks. Deferred.
- **Binary quantization (1 bit per dimension).** Recall drops sharply for many embedding models. Rejected for this version.
- **16-bit floats.** Only 2 times smaller. Possible later.

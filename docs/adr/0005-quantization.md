# ADR-0005: Vector quantization (int8 per-dimension scalar, float32 rerank)

Status: Accepted
Date: 2026-12-04

## Context

A `float` uses 4 bytes per dimension. For 1,000,000 vectors of dimension 768, that is about 3 GB. Quantization stores each dimension in fewer bits. The goal is less memory traffic per query, with recall close to float32.

## Decision

1. **Scheme:** per-dimension scalar quantization to 8 bits (`byte`, read as unsigned).
   - For each segment, compute the 0.1% and 99.9% quantiles of each dimension. Values outside this range are clipped.
   - Map each value to an integer from 0 to 255 with a per-dimension scale and offset.
   - The segment header stores the scale and offset arrays (`float[]`).
2. **Storage:** a quantized segment stores the int8 codes and the float32 vectors.
3. **Search:**
   - Score int8 codes one block of rows at a time. Dequantize each block into a small `float[]` buffer, then compute the metric as in the float32 path.
   - Rerank the top `k * oversample` candidates with the float32 vectors. Phase 1 sets the default `oversample` by measurement.
   - A full float32 copy of a segment is never built in memory.
4. **Scope:** a per-collection setting: `storage = FLOAT32 | INT8`.
5. **Normalization:** for cosine collections, vectors are normalized before quantization.
6. **Memtable:** keeps float32 vectors. Quantization occurs at flush.

## Expected result

- Scanned vector data is 4 times smaller than float32.
- Disk use is about 1.25 times float32.
- With rerank, recall@10 is within 1 point of float32 exact. Recall without rerank is also reported.

## Consequences

- Dequantization adds work per block. The benchmark reports the latency effect.
- Rerank reads float32 rows from disk. With memory mapping, these reads are random. The benchmark reports this cost.
- A change to the storage setting of a collection requires a rebuild of its segments. The API rejects the change and points to a rebuild.
- The recall test uses data whose dimensions have different ranges, and a real dataset.

## Alternatives considered

- **Min and max ranges.** One outlier can use the full 8-bit range. Rejected.
- **Int8 only, no float32.** 4 times smaller on disk, but no rerank, so lower recall. Rejected.
- **Product quantization.** Smaller codes, but needs trained codebooks. Deferred.
- **Binary quantization (1 bit per dimension).** Recall drops sharply for many embedding models. Rejected for this version.
- **16-bit floats.** Only 2 times smaller. Possible later.
- **Integer dot products without dequantization.** Faster. Possible later.

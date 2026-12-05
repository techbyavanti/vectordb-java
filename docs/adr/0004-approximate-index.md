# ADR-0004: Approximate index (HNSW) and filtered search

Status: Proposed. Phase 2 measurements set the parameters and thresholds.
Date: 2026-12-04

## Context

Exact search compares the query with every record, so its cost grows linearly with the collection size. Approximate nearest-neighbor (ANN) search accepts a small loss of recall for lower latency. Recall@k is the fraction of the true top k that the index returns.

## Decision

1. **Index type:** HNSW (layered neighbor graphs) first.
2. **Where graphs are built:**
   - The memtable stays exact.
   - Segments below a size threshold (default 20,000 rows) are searched exactly.
   - HNSW graphs are built at compaction, one graph per segment.
   - A partly written graph file is rebuilt on open. It is never used.
3. **Filtered search:** three strategies. The engine selects one per segment from the filter cardinality:
   - Exact search over the filtered rows, when the filter keeps few rows.
   - In-graph filtering: skip non-matching nodes during traversal. The result is still approximate.
   - Post-filtering with oversampling: get `k * factor` candidates, then filter them.
   Phase 2 measures all three at 1%, 10%, 50%, and 90% selectivity and sets the thresholds.
4. **Parameters recorded:** `M`, `efConstruction`, `efSearch`, the sweep range, the random seed, and recall and latency for each setting, under `benchmarks/reports/`.

## Evaluation

- Datasets: SIFT (128 dimensions, L2), GloVe-100 (angular), and one 768-dimension text-embedding set.
- Output: recall-vs-QPS curves, build time, and memory.
- Recall is tie-aware (ann-benchmarks rule): a result counts when its distance is at most the true k-th distance plus 1e-3. SIFT contains duplicate vectors, so ID-only recall understates correct results.
- Target: recall@10 of at least 0.95 at 1M vectors (SIFT), with p50 latency at least 10 times lower than exact search (exact p50 on SIFT-1M: 38.1 ms on the development machine, see `benchmarks/reports/exact-baseline.md`).
- The JVM compiles hot loops to machine code, so a Java graph search is expected to meet the target without native code. If it does not, choose between tuning and an optional native library, and record the result here.

## Consequences

- Each segment stores its own graph. Compaction builds a new graph for the new segment.
- Small segments cost no graph build time.
- Graph memory is reported per segment.

## Alternatives considered

- **IVF (clusters).** Simpler to build. Recall depends strongly on how many clusters are searched. Deferred.
- **Product quantization.** Low memory, lower recall without rerank. Deferred.
- **A graph at every flush.** Build cost at every 10,000 records for little gain. Rejected.

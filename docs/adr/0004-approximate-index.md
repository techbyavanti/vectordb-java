# ADR-0004: Approximate index (HNSW) and filtered search

Status: Accepted. Phase 2 measurements set the default parameters and the filter thresholds.
Date: 2026-12-07

## Context

Exact search compares the query with every record, so its cost grows linearly with the collection size. Approximate nearest-neighbor (ANN) search accepts a small loss of recall for lower latency. Recall@k is the fraction of the true top k that the index returns.

## Open-source designs compared

Sources read on GitHub on 2026-12-07: hnswlib `hnswlib/hnswalg.h` and `README.md`; Lucene `util/hnsw/HnswGraphBuilder.java`, `util/hnsw/HnswGraphSearcher.java`, and `codecs/lucene99/Lucene99HnswVectorsFormat.java`; the JVector README and `GraphIndexBuilder` examples.

| Topic | hnswlib | Lucene | JVector | This project |
|---|---|---|---|---|
| Graph | Layered HNSW | Layered HNSW, one graph per segment | HNSW layers with Vamana (DiskANN) edges in each layer | Layered HNSW, one graph per segment (as Lucene) |
| Max neighbors | `M` (default 16) on upper levels, `2 * M` on level 0 | Same (`DEFAULT_MAX_CONN = 16`) | Degree 16 in the examples | Same: `M = 16`, `2 * M` on level 0 |
| Build beam | `ef_construction` (default 200) | `beamWidth` (`DEFAULT_BEAM_WIDTH = 100`) | Construction depth 100 in the examples | `efConstruction`, default set by the Phase 2 sweep |
| Level of a node | `floor(-ln(U) * mult)`, `mult = 1 / ln(M)` | Same, `ml = 1 / ln(M)`, fixed seed 42 | Hierarchy from HNSW | Same as Lucene, seed 42, so a build is repeatable |
| Neighbor selection | Heuristic 2: take candidates best first; drop one that is closer to an already selected neighbor than to the new node | Same rule ("diversity check") | Vamana rule with `alpha` (1.2 in the examples) | Same as hnswlib and Lucene (alpha = 1) |
| Full neighbor list on a back link | Run the heuristic again over the old list plus the new node: O(M²) scores per back link | Add the new node, then remove the worst non-diverse neighbor, else the worst: usually a few scores | Temporary overflow (`neighborOverflow`), then prune | As Lucene, because a back link happens for each selected neighbor of each insertion, and the build has no SIMD |
| Deleted or filtered nodes in search | Marked deleted, skipped in results | `acceptOrds`: traverse all nodes, collect only accepted ones | Not compared | As Lucene: traverse through deleted rows, collect only live rows |
| Storage | One in-memory index, saved as one file | `.vex`: per level, per node, a count and delta-coded neighbor IDs, plus an offsets table | On-disk graph with vectors inline | Fixed-width neighbor slots in the segment file (decision 3) |

## Decision

1. **Index type:** HNSW, in the package `dev.vectordb.index`. That package uses only the JDK and sees vectors only through a scorer interface, so it does not depend on the storage layer (an ArchUnit rule checks this).
2. **Where graphs are built:**
   - The memtable stays exact.
   - Every segment written with at least `minRows` rows (default 20,000) gets a graph, built from its float32 vectors before the file is written. With the default memtable of 10,000 IDs, flushes write smaller segments, so in practice compactions build the graphs.
   - A segment with fewer rows has no graph and is searched exactly.
   - Search uses the graph of a segment only when the segment has at least `minRows` rows and the query has no filter. `Hnsw.OFF` (`minRows` = `Integer.MAX_VALUE`) therefore turns off both the builds and the use of existing graphs; the benchmarks use it to measure exact search on the same collection.
3. **Storage:** the graph is a section of the segment file, after the int8 section, under the same CRC32C footer. A flush or a compaction still writes one file, and a partly written graph cannot be used: the checksum fails, and the manifest never lists the file. Layout:
   - Header: `M`, the level-0 maximum (`2 * M`), the top level, the entry node, and the byte offset of each level.
   - Level 0: one slot per row: the neighbor count, then `2 * M` neighbor rows (unused slots are -1).
   - Each upper level: the number of nodes, their rows in ascending order, then one slot per node: the count and `M` neighbor rows.
   - Fixed-width slots give the neighbors of a node with one multiplication on level 0 and one binary search on upper levels, read in place from the memory map. Lucene's delta coding is smaller (about 2 bytes per neighbor instead of 4), but needs decoding and an offsets table.
4. **Build:** nodes are inserted in row order. The level of a node is `floor(-ln(U) * (1 / ln M))` with a `SplittableRandom` of seed 42. Each insertion descends with a beam of 1 to its level, then searches each lower level with a beam of `efConstruction`, selects neighbors with the diversity rule, and adds back links. The build keeps the score of each link, so a full neighbor list is pruned without new scores for the existing links. Scores use the float32 vectors and the collection metric (higher is better; L2 uses the negative squared distance).
5. **Search:** descend with a beam of 1 from the entry node to level 1, then search level 0 with a beam of `max(efSearch, k)`. Rows that are deleted, or that have a pending tombstone, are traversed but not collected. Graph results have exact float32 scores, so int8 rerank does not apply to them.
6. **Filtered search:** three strategies, selected per segment from the filter cardinality: exact search over the filtered rows, in-graph filtering (traverse all nodes, collect only matching ones), and post-filtering with oversampling. Phase 2 measures all three at 1%, 10%, 50%, and 90% selectivity and sets the thresholds. Until then, a segment with a filter is searched exactly.
7. **Parameters recorded:** `M`, `efConstruction`, `efSearch`, `minRows`, the sweep range, the seed, and recall and latency for each setting, under `benchmarks/reports/`.

## Evaluation

- Datasets: SIFT (128 dimensions, L2), GloVe-100 (angular), and one 768-dimension text-embedding set.
- Output: recall-vs-QPS curves, build time, and graph size.
- Recall is tie-aware (ann-benchmarks rule): a result counts when its distance is at most the true k-th distance plus 1e-3. SIFT contains duplicate vectors, so ID-only recall understates correct results.
- Target: recall@10 of at least 0.95 at 1M vectors (SIFT), with p50 latency at least 10 times lower than exact search measured in the same run (lesson L20).
- The JVM compiles hot loops to machine code, so a Java graph search is expected to meet the target without native code. If it does not, choose between tuning and an optional native library, and record the result here.

## Consequences

- Each segment stores its own graph. Compaction builds a new graph for the new segment, and the build time adds to the compaction time. Compaction holds the writer lock, so writes wait during a graph build.
- A search visits every segment: graph segments with HNSW, and small segments and the memtable exactly. The number of small segments therefore sets a floor on latency.
- Graph size: level 0 uses `4 * (1 + 2 * M)` bytes per row (132 bytes for `M = 16`), plus a small part for upper levels.
- Tests: recall of the graph against exact search for all three metrics; deleted rows are never returned; the graph is the same for the same seed; neighbor counts stay within limits; the stored graph equals the built graph; a changed byte in the graph section is detected.

## Alternatives considered

- **IVF (clusters).** Simpler to build. Recall depends strongly on how many clusters are searched. Deferred.
- **Product quantization.** Low memory, lower recall without rerank. Deferred.
- **A graph at every flush.** Build cost at every 10,000 records for little gain over an exact scan of 10,000 rows. Rejected.
- **The graph in a second file per segment.** Two files per compaction, and two checksums to keep consistent (the same reason as for the int8 codes, ADR-0005). Rejected.
- **Lucene's delta-coded neighbor lists.** About half the size, but each visit decodes a list. Possible later, if graph memory matters.
- **Vamana edges (JVector, DiskANN).** Better for graphs on disk; one more parameter (`alpha`). Deferred.
- **Merge input graphs instead of a new build (Lucene `IncrementalHnswGraphMerger`).** Faster compactions. Deferred until build time is measured.

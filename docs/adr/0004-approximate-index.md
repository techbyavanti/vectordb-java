# ADR-0004: Approximate indexes (HNSW and IVF) and filtered search

Status: Accepted. Phase 2 measurements set the default parameters and the filter thresholds; Phase 6 added the metadata index (decision 7); Phase 7 added IVF lists (decision 9).
Date: 2026-12-07

## Context

Exact search compares the query with every record, so its cost grows linearly with the collection size. Approximate nearest-neighbor (ANN) search accepts a small loss of recall for lower latency. Recall@k is the fraction of the true top k that the index returns.

## Open-source designs compared

Sources read on GitHub on 2026-12-07: hnswlib `hnswlib/hnswalg.h` and `README.md`; Lucene `util/hnsw/HnswGraphBuilder.java`, `util/hnsw/HnswGraphSearcher.java`, `codecs/lucene99/Lucene99HnswVectorsFormat.java`, and `search/AbstractKnnVectorQuery.java`; the JVector README and `GraphIndexBuilder` examples; the Qdrant indexing and query-planning documentation; the Weaviate filtering documentation. For the metadata index, read on 2026-12-14: Qdrant `lib/segment/src/index/hnsw_index/hnsw/read_view/dispatch.rs` (cardinality plan) and `lib/segment/src/types.rs` (`PayloadSchemaType`); Weaviate `usecases/schema/class.go` (`setPropertyDefaultIndexing`); the Milvus scalar index types (`internal/util/indexparamcheck`); Lucene `search/IndexOrDocValuesQuery.java`. For IVF, read on 2026-12-18: pgvector `README.md`, `src/ivfbuild.c`, `src/ivfkmeans.c`, and `src/ivfflat.h`; FAISS `faiss/Clustering.h` and `faiss/IndexIVF.h`; the Milvus IVF_FLAT guide (`milvus-docs`, `ivf-flat.md`) and `configs/milvus.yaml` (`interimIndex`); LanceDB `python/python/lance/dataset.py` and `util.py`.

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

Filtered search:

| Project | Filter cardinality | Strategy choice |
|---|---|---|
| Lucene | Exact: the filter is a bit set with a cost | Exact search when the cost is at most k; else graph search with `acceptOrds` and a visit limit of cost + 1; exact search when it reaches the limit |
| Qdrant | Estimated from the payload index | Full scan below `full_scan_threshold` (10,000 KB of vectors); else filterable HNSW |
| Weaviate | From the inverted index | ACORN (default since 1.34); flat search below `flatSearchCutOff` |
| This project | Exact from the metadata index of the segment for indexed fields (decision 7); else estimated from a random sample of 256 rows | Exact scan below 15% (index) or 3% (sample); else in-graph filtering with a visit limit of rows / 4 and an exact fallback (measured, decisions 6 and 7) |

IVF (inverted file with k-means lists):

| Topic | pgvector `ivfflat` | FAISS `IndexIVFFlat` | Milvus `IVF_FLAT` | LanceDB IVF | This project |
|---|---|---|---|---|---|
| Lists | Chosen by the user (`lists`, default 100, at most 32,768); the guide: `rows / 1000` up to 1,000,000 rows, `sqrt(rows)` above | Chosen by the user (`nlist`) | `nlist` 1 to 65,536, default 128; guide range 32 to 4,096 | `rows / 8,192` (target list size), 1 to 4,096 | `round(sqrt(rows))` per segment: 100 lists for 10,000 rows, 800 for 640,000 |
| Training sample | `50 * lists` rows (reservoir sample) | At most 256 rows per list (`max_points_per_centroid`); warns below 39 | Not read | 256 rows per list (`sample_rate`) | At most 256 rows per list (FAISS) |
| k-means | Elkan, up to 500 iterations, k-means++ start | Lloyd, 25 iterations (`niter`), random start, seed 1234, split of a large list for an empty one | Not read | 50 iterations (`max_iters`) | As FAISS: Lloyd, 25 iterations, random start, seed 1234, split of a large list |
| Cosine and inner product | Spherical k-means (unit-length centroids) | `spherical` option | Not read | Not read | Spherical k-means for cosine and dot product (as pgvector) |
| Lists read per query | `probes`, default `sqrt(lists)` | `nprobe`, default 1 | `nprobe`, default 8 | `nprobes`, at least 20 in the examples read | `nprobe` per segment, default 32 |
| Where the rows are | In the list pages of the index (a copy of each vector) | A copy of each vector in its list | In the index file of the segment | In the index file | The segment rows themselves, in list order: no copy |
| Small or new data | An index needs data before it is built | Not applicable | An interim IVF index for growing segments (`interimIndex`, `nlist` 128, `nprobe` 16) | Not read | Flushed segments are scanned exactly until the merge thread builds their lists, as for graphs |

Metadata index:

| Project | Which fields | Structure | Where | Plan |
|---|---|---|---|---|
| Qdrant | Fields the user indexes on purpose (`create_field_index`), with a type: keyword, integer, float, bool, geo, text, datetime, uuid | Per type: map from value to points, numeric ranges | Per segment, in memory or on disk | Cardinality (min, expected, max) from the index: full scan below `full_scan_threshold`, graph above it, a sample between |
| Weaviate | Every property by default (`indexFilterable = true`) | Inverted index with roaring bitmaps | Per shard, on disk | Flat search below `flatSearchCutOff`, else ACORN |
| Milvus | Fields the user indexes (`INVERTED`, `STL_SORT`, `BITMAP`, `Trie`) | One structure per index type | Per segment | Bitset from the scalar filter, then vector search |
| Lucene | Every indexed field | Terms (postings) and points (BKD tree), plus doc values | Per segment, on disk | `IndexOrDocValuesQuery`: the index leads when it is cheaper, doc values check otherwise |
| This project | Fields named when the collection is created (`indexedFields`) | Strings and booleans: value to sorted rows; numbers: sorted values with their rows | Per segment, in memory, built from the segment metadata on first use | Exact count from the index; scan of the index rows below 15%, graph above |

## Decision

1. **Index types:** HNSW (the default), in the package `dev.vectordb.index`, and IVF lists (decision 9). The `index` package uses only the JDK and sees vectors only through a scorer interface, so it does not depend on the storage layer (an ArchUnit rule checks this). `CollectionOptions.index` (`IndexKind`) sets the index that the merge thread builds; each `IndexKind` constant builds its own index, so a new kind does not change the merge code. A search uses the index that each segment has, so a collection that changes its kind stays correct while the merge thread rewrites its segments.
2. **Where graphs are built:**
   - The memtable stays exact.
   - A flush writes its segment without a graph, so a flush stays short (writes wait for it).
   - The merge thread (ADR-0001 decision 10) builds the graphs: every merge builds a graph for its new segment when it has at least `minRows` rows (default 5,000), and when no tier merge is due, the merge thread rewrites the oldest segment that has no graph but at least `minRows` live rows, with its graph. With the default memtable of 10,000 IDs, every flushed segment gets a graph soon after the flush.
   - Comparison: Lucene builds the graph while it buffers vectors (`Lucene99HnswVectorsWriter.FieldWriter`), so a flushed segment has one, and a merge starts from the largest input graph (`IncrementalHnswGraphMerger`); that cost falls on the writes. Qdrant keeps small "plain" segments, searched exactly, below `indexing_threshold_kb` (default 10,000 KB, about 10,000 vectors of 256 dimensions) and indexes them with a background optimizer. This project follows Qdrant: graphs are built in the background.
   - A segment below `minRows` has no graph and is searched exactly.
   - Search uses the graph of a segment only when the segment has at least `minRows` rows and the query has no filter. `HnswOptions.OFF` (`minRows` = `Integer.MAX_VALUE`) therefore turns off both the builds and the use of existing graphs; the benchmarks use it to measure exact search on the same collection.
   - The default `minRows` comes from `benchmarks/reports/hnsw-min-rows.md` (below): 5,000 gives every flushed segment a graph, and also the last, partly filled segment of a collection the size of FiQA.
3. **Storage:** the graph is a section of the segment file, after the int8 section, under the same CRC32C footer. A flush or a compaction still writes one file, and a partly written graph cannot be used: the checksum fails, and the manifest never lists the file. Layout:
   - Header: `M`, the level-0 maximum (`2 * M`), the top level, the entry node, and the byte offset of each level.
   - Level 0: one slot per row: the neighbor count, then `2 * M` neighbor rows (unused slots are -1).
   - Each upper level: the number of nodes, their rows in ascending order, then one slot per node: the count and `M` neighbor rows.
   - Fixed-width slots give the neighbors of a node with one multiplication on level 0 and one binary search on upper levels, read in place from the memory map. Lucene's delta coding is smaller (about 2 bytes per neighbor instead of 4), but needs decoding and an offsets table.
4. **Build:** nodes are inserted in row order. The level of a node is `floor(-ln(U) * (1 / ln M))` with a `SplittableRandom` of seed 42. Each insertion descends with a beam of 1 to its level, then searches each lower level with a beam of `efConstruction`, selects neighbors with the diversity rule, and adds back links. The build keeps the score of each link, so a full neighbor list is pruned without new scores for the existing links. Scores use the float32 vectors and the collection metric (higher is better; L2 uses the negative squared distance).
5. **Search:** descend with a beam of 1 from the entry node to level 1, then search level 0 with a beam of `max(efSearch, k)`. Rows that are deleted, or that have a pending tombstone, are traversed but not collected. Graph results have exact float32 scores, so int8 rerank does not apply to them.
6. **Filtered search** on a graph segment (`FilterStrategy`; small segments and the memtable are always scanned exactly). Each strategy is one `GraphFilter` class, held by its enum constant, so a new strategy does not change the search code (`SegmentSearch`):
   - The filter is a Java predicate on decoded metadata. When the metadata index of the segment answers it (decision 7), the selectivity is the exact count of index rows. Otherwise it is estimated from 256 rows drawn at random with a seed per segment (repeatable). A fixed stride was rejected: it aliased with periodic data (lesson L22).
   - `EXACT`: scan every row; decode metadata only for rows that can enter the top k. Its cost does not depend on the selectivity.
   - `IN_GRAPH`: traverse the graph, collect only live matching rows. It stops after scoring `rows / 4` rows, because one visit (a random vector read and a metadata decode) costs several sequential scan rows; then, or when it finds fewer matches than expected, the segment is scanned exactly (as Lucene falls back).
   - `POST_FILTER`: graph search for `1.5 * k / selectivity` live rows, then filter them; exact scan when fewer than k match.
   - `AUTO` (default): `EXACT` when the selectivity is below 3% (sampled) or 15% (index, decision 7), or at most k rows are expected to match, else `IN_GRAPH`. Set by the measurements below.
7. **Metadata index** (Phase 6, `MetadataIndex`, `FieldIndex`, `SegmentFilter`):
   - The fields are named when the collection is created (`CollectionOptions.indexedFields`, HTTP `indexedFields`), as in Qdrant and Milvus. They are stored in the collection settings and cannot change, so a field that holds unique text (a title) is indexed only on request. Weaviate's default (all fields) was rejected for an in-memory index: its memory grows with every field.
   - Each segment builds its index once, from the metadata of its rows, on first use. The open of a collection and the merge thread build it in advance, outside the writer lock, so a merge adds no write stall. On SIFT-1M (1,000,000 rows, one numeric field) the open with the index build takes 1.27 to 2.80 s.
   - Strings and booleans map to the sorted rows that hold each value. Numbers (as `double`, as `Filters` compares them) are sorted with their rows, so a range is two binary searches. Lists, maps, and NaN are not indexed; no equality or range filter matches them.
   - `Filters` returns filters that can answer from the index (`IndexableFilter`): equality, `in`, the four range operators, `and` (intersection of the clauses that the index answers), and `or` (union, only when the index answers every clause). The answer is a bit set of rows and a flag: exact, or a superset that the filter checks again (an `and` with a clause on a field without an index; an integer equality above 2^53). Other predicates work as before, without the index.
   - With an index answer, the selectivity is the exact count, and the exact scan scores only the index rows. Measured, that scan is faster than a block scan of all rows up to 50% selectivity and equal at 90%, so it is used at every selectivity. `AUTO` uses the exact scan below 15% when the index answers (measured crossover between 10% and 20%, see below) and below 3% for a sampled filter.
8. **Parameters recorded:** `M`, `efConstruction`, `efSearch`, `minRows`, the sweep range, the seed, and recall and latency for each setting, under `benchmarks/reports/`.
9. **IVF lists** (Phase 7, `IvfOptions`, `KMeans`, `IvfLists`):
   - A segment of at least `IvfOptions.minRows` rows (default 5,000, as for graphs) gets `round(sqrt(rows))` lists. The merge thread trains k-means on the float32 vectors with the FAISS defaults (at most 256 sample rows per list, 25 Lloyd iterations, random start, seed 1234, an empty list takes half of a large list), then assigns every row to its nearest centroid. Spherical k-means (unit-length centroids, nearest by dot product) is used for cosine and dot product, as in pgvector; L2 uses the squared distance.
   - The merge writes the rows in list order (stable within a list), so each list is one range of rows. The IVF section of the segment file holds only the centroids and the first row of each list (`lists * dim * 4 + (lists + 2) * 4` bytes). A search reads each list with the same block scan as an exact scan, so int8 codes with rerank, deleted rows, and filters work without other changes. Because the rows move, the merge maps the record locations, the record moves, and the carried deletes to the new rows; tests check this with a mutation that leaves the rows unmapped.
   - The section is behind header field 104, which is 0 in older segment files, so the format version did not change.
   - Search: score all centroids of a segment, read the `nprobe` best lists (`IvfOptions.nprobe`, default 32, set by the measurement below), and read the other lists too when the lists read are expected to hold fewer than k live matching rows. A filter below the exact-scan limit of decision 6 scans the segment exactly, as for a graph. With `nprobe` at least the number of lists, the search is exact (test against brute force for all three metrics and with filters).
   - IVF is available in the core library (`CollectionOptions.withIndex(IndexKind.IVF)`). The HTTP API does not expose it, because the service fixes the index settings (ADR-0009).

## Evaluation

- Datasets: SIFT (128 dimensions, L2), GloVe-100 (angular), and one 768-dimension text-embedding set.
- Output: recall-vs-QPS curves, build time, and graph size.
- Recall is tie-aware (ann-benchmarks rule): a result counts when its distance is at most the true k-th distance plus 1e-3. SIFT contains duplicate vectors, so ID-only recall understates correct results.
- Target: recall@10 of at least 0.95 at 1M vectors (SIFT), with p50 latency at least 10 times lower than exact search measured in the same run (lesson L20).
- The JVM compiles hot loops to machine code, so a Java graph search is expected to meet the target without native code. If it does not, choose between tuning and an optional native library, and record the result here.

## Measured result

Reports: `benchmarks/reports/hnsw.md` (SIFT-1M, GloVe-100, and FiQA-768 in one run, with `minRows = 20,000`) and `benchmarks/reports/hnsw-768.md` (FiQA-768 with `minRows = 5,000`). 1,000 queries, warm page cache, one thread, `M = 16`, `efConstruction = 100`. Speedup = exact p50 / p50, with exact search on the same collection in the same run.

SIFT-1M (128 dimensions, L2). 9 segments: 5 with graphs (one of 640,000 rows and four of 80,000) and 4 flushed segments of 10,000 rows without graphs. Exact p50 33.3 ms.

| efSearch | recall@10 (ties) | p50 | p95 | speedup |
|---|---|---|---|---|
| 10 | 0.814 | 1.54 ms | 1.60 ms | 21.6 |
| 20 | 0.901 | 1.63 ms | 1.72 ms | 20.4 |
| 40 | 0.961 | 1.81 ms | 1.90 ms | 18.5 |
| 80 | 0.985 | 2.13 ms | 2.31 ms | 15.7 |
| 160 | 0.996 | 2.69 ms | 2.99 ms | 12.4 |
| 320 | 0.999 | 3.63 ms | 4.15 ms | 9.2 |

GloVe-100 (100 dimensions, cosine, 1,183,514 rows). 14 segments: 7 with graphs, 63,514 rows without. Exact p50 31.1 ms.

| efSearch | recall@10 (ties) | p50 | p95 | speedup |
|---|---|---|---|---|
| 10 | 0.630 | 1.96 ms | 2.04 ms | 15.9 |
| 20 | 0.739 | 2.13 ms | 2.29 ms | 14.6 |
| 40 | 0.825 | 2.41 ms | 2.59 ms | 12.9 |
| 80 | 0.885 | 2.92 ms | 3.20 ms | 10.7 |
| 160 | 0.931 | 3.91 ms | 4.40 ms | 8.0 |
| 320 | 0.962 | 5.67 ms | 6.38 ms | 5.5 |

FiQA-768 (BEIR FiQA corpus, BAAI/bge-base-en-v1.5, 768 dimensions, cosine, 57,638 rows; ground truth by double-precision brute force). With `minRows = 20,000`, its 6 segments of at most 10,000 rows get no graphs, and search is exact (p50 18.8 ms). With `minRows = 5,000`, all 6 segments have graphs. Exact p50 18.2 ms.

| efSearch | recall@10 (ties) | p50 | p95 | speedup |
|---|---|---|---|---|
| 10 | 0.883 | 0.61 ms | 0.80 ms | 29.9 |
| 20 | 0.941 | 0.88 ms | 1.11 ms | 20.8 |
| 40 | 0.977 | 1.40 ms | 1.73 ms | 13.0 |
| 80 | 0.991 | 2.29 ms | 2.87 ms | 8.0 |
| 160 | 0.996 | 3.78 ms | 4.73 ms | 4.8 |
| 320 | 0.998 | 6.25 ms | 7.76 ms | 2.9 |

- SIFT: the target is met from `efSearch = 40` (recall 0.961, 18.5 times faster) to 160 (0.996, 12.4 times). The default `efSearch = 100` lies between the measured 80 and 160 rows.
- GloVe is harder for the same graph settings: recall@10 is 0.885 at `efSearch = 80` and 0.931 at 160, and 0.95 needs about 320 (0.962, 5.5 times faster). With the default `efSearch = 100`, expect about 0.9 on data like GloVe. A larger `M` for such data is not measured yet (backlog).
- FiQA-768: 0.977 at `efSearch = 40` (13.0 times faster), 0.991 at 80 (8.0 times). At 768 dimensions one vector costs 6 times more than at 128, so the speedup falls faster with `efSearch` than on SIFT.
- Rows without graphs set a latency floor. On SIFT, the 40,000 such rows cost about 1.3 ms (a linear estimate from the exact p50), most of the 1.54 ms at `efSearch = 10`.
- Build time: writing SIFT-1M took 256 s and GloVe 414 s, most of it in graph builds; FiQA-768 took 32.1 s with graphs and 1.3 s without. In these runs, compactions ran inline, so writes waited during each build; compactions now run in the background (ADR-0001 decision 10).
- Graph size (level 0): 126.7 MB for SIFT (132 bytes per row in graphs) against 512 MB of float32 vectors; 147.8 MB for GloVe; 7.6 MB for FiQA-768 against 177 MB of vectors.
- These latencies are lower than an earlier SIFT run on the same code (exact 65.8 ms) because the machine had less other load. Only ratios within one run are compared (lesson L20).

Small segments: `benchmarks/reports/hnsw-min-rows.md`, the same code with `minRows` 20,000 (the layout before background indexing: flushed segments of 10,000 rows stay exact), 10,000, and 5,000, in one run. p50 latency, speedup against exact search in the same run, recall@10 (ties):

| Dataset, `efSearch` | `minRows` 20,000 | `minRows` 10,000 | `minRows` 5,000 |
|---|---|---|---|
| SIFT-1M, 40 | 1.86 ms, 18.4×, 0.961 | 0.71 ms, 48.4×, 0.961 | 0.65 ms, 52.4×, 0.962 |
| SIFT-1M, 160 | 2.75 ms, 12.4×, 0.996 | 1.90 ms, 18.0×, 0.996 | 1.85 ms, 18.5×, 0.996 |
| FiQA-768, 40 | 18.48 ms, 1.0× (no graphs), 1.000 | 3.70 ms, 4.9×, 0.980 | 1.42 ms, 12.9×, 0.977 |
| FiQA-768, 80 | 18.53 ms, 1.0×, 1.000 | 4.47 ms, 4.1×, 0.993 | 2.35 ms, 7.8×, 0.991 |

- On SIFT-1M, the 40,000 rows of four flushed segments were scanned exactly with `minRows` 20,000; with graphs on them, search at the same recall is 2.6 to 2.9 times faster at `efSearch` 40.
- On FiQA-768 (57,638 rows), `minRows` 10,000 leaves the last segment of 7,638 rows exact, and that segment sets the latency; 5,000 gives every segment a graph.
- Writes take about as long in all three layouts (SIFT-1M: 268 to 289 s until every merge ended), because the graphs are built on the merge thread.

Filtered search: `benchmarks/reports/filtered-search.md` (SIFT-1M, 300 queries, `efSearch = 100`; metadata `bucket = row % 100`; reference: exact filtered search in the same run). p50 in ms, recall@10 in brackets when below 1.000.

| Filter keeps | AUTO | EXACT | IN_GRAPH | POST_FILTER (p95) |
|---|---|---|---|---|
| 1% | 72.6 | 72.7 | 117.9 | 64.7 (75.5) |
| 2% | 70.8 | 70.6 | 66.9 (p95 93.0) | 22.8 [0.999] (62.2) |
| 5% | 35.6 [0.999] | 69.4 | 36.3 [0.999] | 15.0 [0.988] (59.9) |
| 10% | 22.7 | 68.6 | 23.2 | 7.1 [0.976] (54.2) |
| 20% | 15.1 [0.999] | 68.6 | 15.7 [0.999] | 6.3 [0.978] (49.9) |
| 50% | 9.3 [0.996] | 68.4 | 9.2 [0.996] | 5.9 [0.989] (11.7) |
| 90% | 7.2 [0.993] | 68.8 | 7.1 [0.993] | 5.8 [0.992] (7.1) |

- `EXACT` costs about 70 ms at every selectivity. `IN_GRAPH` is 1.9 to 9.5 times faster from 5% up, and slower below 2%, where it reaches its visit limit and then scans. AUTO follows the better of the two at every measured point.
- `POST_FILTER` has the lowest p50 from 2% up, but its p95 is 50 to 62 ms from 2% to 20% (a segment with fewer than k matching candidates is scanned in full) and its recall is 0.976 to 0.989. AUTO does not use it. Post-filtering with an in-graph fallback instead of a full scan is in the backlog.
- Filtered graph search costs more than unfiltered (9.3 ms at 50% against about 5 ms), because each visit decodes metadata. The metadata index (decision 7) removes the sample and the decodes for indexed fields.

Metadata index: `benchmarks/reports/metadata-index.md` (SIFT-1M, 300 queries after 50 warm-up queries, metadata `bucket = row % 100` as an indexed field). The filter `bucket < p` runs two ways on the same collection: `Filters.lessThan`, which the index answers, and a lambda with the same result, which it cannot read. Each filter runs all its queries in one pass (lesson L35). Each strategy runs three times, in separate opens, in the order `EXACT`, `AUTO`, `IN_GRAPH`:

```
scripts/run.sh bench MetadataIndexReport --datasets sift-128-euclidean \
    --strategies EXACT,AUTO,IN_GRAPH,EXACT,AUTO,IN_GRAPH,EXACT,AUTO,IN_GRAPH
```

Median p50 of the three runs, in ms. Reference for recall: the first `EXACT` run without the index; recall@10 is 1.000 unless shown in brackets, and the same for both filters.

| Filter keeps | EXACT, no index | EXACT, index | IN_GRAPH, index | AUTO, index | AUTO / faster of EXACT and IN_GRAPH |
|---|---|---|---|---|---|
| 1% | 32.98 | 0.52 | 47.55 | 0.51 | 0.99 |
| 2% | 32.41 | 0.96 | 34.43 | 0.97 | 1.02 |
| 5% | 31.55 | 4.55 | 19.55 | 4.77 | 1.05 |
| 10% | 30.92 | 8.90 | 12.25 | 9.49 | 1.07 |
| 15% | 30.85 | 11.30 | 10.24 | 9.18 (graph) [0.999] | 0.90 |
| 20% | 30.65 | 12.42 | 6.92 | 7.31 (graph) [0.999] | 1.06 |
| 50% | 30.90 | 20.71 | 4.19 | 4.68 (graph) [0.996] | 1.12 |
| 90% | 30.73 | 31.96 | 2.87 | 3.03 (graph) [0.992] | 1.06 |

- At 1%, the index makes filtered search 65 times faster (`AUTO` 0.51 against `EXACT` without the index 32.98 ms), at recall 1.000. The exact scan without an index takes about 31 to 33 ms (about 70 ms in the Phase 2 table above) because of the scan kernels of ADR-0010.
- The scan of the index rows is faster than the graph at 10% (8.90 against 12.25 ms) and slower at 15% (11.30 against 10.24 ms). The Phase 6 run, with the two filters query by query in turn, put the crossover between 15% and 20%. The `AUTO` limit stays at 15%: in both runs, the scan and the graph differ by at most 11% between 10% and 20%.
- `AUTO` is within 7% of the faster strategy at 7 of 8 points. At 50%, its median is 12% higher than `IN_GRAPH`, although both run the same graph search; the three runs overlap (`AUTO` 4.24 to 4.79 ms, `IN_GRAPH` 3.94 to 4.54 ms).
- Without the index, at 5%, the exact scan (31.55 ms) is faster than the graph (`IN_GRAPH` 37.52 ms, `AUTO` 36.29 ms), so the 3% limit for a sampled filter is low for this data. At 10%, the graph is faster (23.65 against 30.92 ms).
- The open of the collection, with the index build, took 1.27 to 2.80 s in four runs on 2026-12-18.

IVF against HNSW: `benchmarks/reports/ivf-hnsw.md` (2026-12-18, `IvfReport`). Each dataset was written three times with the default options except the index: without an index, with HNSW, and with IVF; all searches ran in the same run, 1,000 queries after 200 warm-up queries, one thread, warm page cache. Every segment had its index (no rows outside an index). p50 in ms, recall@10 (ties).

| Dataset | Exact p50 | HNSW `efSearch`: recall, p50 | IVF `nprobe`: recall, p50 |
|---|---|---|---|
| SIFT-1M | 30.71 | 40: 0.961, 1.20; 80: 0.986, 1.65; 160: 0.996, 3.16; 320: 0.999, 5.86 | 16: 0.955, 1.51; 32: 0.988, 2.90; 64: 0.998, 5.36; 128: 1.000, 9.81 |
| GloVe-100 | 34.60 | 80: 0.882, 2.75; 160: 0.927, 5.04; 320: 0.962, 9.03 | 16: 0.881, 1.67; 32: 0.938, 3.04; 64: 0.971, 5.78; 128: 0.990, 11.23 |
| FiQA-768 | 9.76 | 20: 0.941, 1.09; 40: 0.977, 1.82; 80: 0.991, 3.09 | 8: 0.937, 0.99; 16: 0.977, 1.82; 32: 0.995, 3.56 |

| Dataset | Index size, HNSW (level 0) | Index size, IVF (centroids and starts) | Index build, HNSW | Index build, IVF |
|---|---|---|---|---|
| SIFT-1M | 132.0 MB | 1.20 MB (2,332 lists) | 302 s | 275 s |
| GloVe-100 | 156.2 MB | 1.05 MB (2,594 lists) | 583 s | 282 s |
| FiQA-768 | 7.61 MB | 1.81 MB (587 lists) | 15 s | 23 s |

Index build = write time with the index minus write time without one (39 s, 36 s, and 3 s), with all background merges.

- SIFT-1M: HNSW is faster at the same recall up to about 0.99 (0.961 at 1.20 ms against IVF 0.955 at 1.51 ms; 0.986 at 1.65 ms against 0.988 at 2.90 ms). At 0.996 to 0.999, the two are about equal (HNSW 0.999 at 5.86 ms, IVF 0.998 at 5.36 ms).
- GloVe-100: IVF is faster at the same recall at every measured point: 0.88 at 1.67 against 2.75 ms, 0.93 to 0.94 at 3.04 against 5.04 ms, and 0.96 to 0.97 at 5.78 against 9.03 ms (1.6 to 1.7 times). The graph with `M = 16` needs a large `efSearch` on this data (above); the lists do not.
- FiQA-768: equal at recall 0.977 (1.82 ms for both); HNSW is a little faster at 0.99 (3.09 against 3.56 ms for 0.995).
- Index size: the IVF section is 4 to 149 times smaller than the level-0 graph, because the rows themselves are the lists.
- Build: IVF took less time than HNSW on the two 1,000,000-row sets (275 against 302 s, 282 against 583 s), and more on FiQA-768 (23 against 15 s): at 768 dimensions, k-means scores every sample row against every centroid in each of 25 iterations, and each merge tier trains again.
- IVF latency grows in proportion to the rows read, so its p95 is close to its p50 (SIFT `nprobe` 32: 2.90 and 4.08 ms; HNSW `efSearch` 80: 1.65 and 2.52 ms).
- Which index: HNSW stays the default, because it is faster at the same recall on SIFT and equal on FiQA-768 up to 0.98. IVF is the better choice for data on which the graph needs a large `efSearch` (as GloVe-100), when index memory matters, or when the build time of large segments matters. The latencies of this run are lower than those of the Phase 2 HNSW table above, because the machine load was different; only ratios within one run are compared (lesson L20).
- `nprobe` 32 is the default: recall@10 0.988 (SIFT), 0.938 (GloVe), and 0.995 (FiQA-768), close to the HNSW default `efSearch` 100.

## Consequences

- Each segment stores its own graph. Compaction builds a new graph for the new segment, and the build time adds to the compaction time. A background compaction builds it without the writer lock, so writes go on during the build (ADR-0001 decision 10).
- A search visits every segment: graph segments with HNSW, and small segments and the memtable exactly. The number of small segments therefore sets a floor on latency.
- Graph size: level 0 uses `4 * (1 + 2 * M)` bytes per row (132 bytes for `M = 16`), plus a small part for upper levels.
- Background compaction (ADR-0001 decision 10) removed the write stall of graph builds, and background indexing of flushed segments removed the latency floor of segments without graphs (`hnsw-min-rows.md`). Next: start a merged graph from its largest input graph, as Lucene does, so that a merge does not rebuild every graph from the start.
- Tests: recall of the graph against exact search for all three metrics; deleted rows are never returned; the graph is the same for the same seed; neighbor counts stay within limits; the stored graph equals the built graph; a changed byte in the graph section is detected.

## Alternatives considered

- **Metadata index in the segment file.** No build at open, and no memory for the index. It needs a new segment format version, a migration of old segments, and new crash tests. Deferred: the build at open takes 1.27 to 2.80 s for 1,000,000 rows.
- **SQL filters in SQLite (a typed key-value table, as Chroma has).** A SQL result is a set of record IDs, and search works on segment rows, so each query would need a join from IDs to rows; each write would add one row per metadata key. Rejected (ADR-0003 decision 7).
- **Index every metadata field (Weaviate's default).** No setting to choose, but an in-memory index then grows with every field, also with unique text. Rejected.

- **IVF with a copy of the vectors in each list (FAISS, pgvector).** No change to the row order, but each vector is stored twice. Rejected: the merge writes a new segment anyway, so it can write the rows in list order.
- **IVF lists as row-number arrays, without a new row order.** No change to the merge, but a list read is a gather of random rows, not a block scan. Rejected for the same reason.
- **A fixed number of lists per collection (Milvus, FAISS).** Segments from 5,000 to 640,000 rows would get lists of very different sizes. Rejected for `sqrt(rows)` per segment.
- **Product quantization.** Low memory, lower recall without rerank. Deferred.
- **A graph at every flush.** Build cost at every 10,000 records for little gain over an exact scan of 10,000 rows. Rejected.
- **The graph in a second file per segment.** Two files per compaction, and two checksums to keep consistent (the same reason as for the int8 codes, ADR-0005). Rejected.
- **Lucene's delta-coded neighbor lists.** About half the size, but each visit decodes a list. Possible later, if graph memory matters.
- **Vamana edges (JVector, DiskANN).** Better for graphs on disk; one more parameter (`alpha`). Deferred.
- **Merge input graphs instead of a new build (Lucene `IncrementalHnswGraphMerger`).** Faster compactions. Deferred until build time is measured.

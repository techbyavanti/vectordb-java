# Evaluation

This document explains how the project measures speed, recall, and search quality, and it summarizes the results. The full tables are in [benchmarks/reports/](../benchmarks/reports), in Markdown and JSON. [runbook.md](runbook.md) lists the command for each report.

## Method

### Rules

- **Same-run baselines.** Each report measures the baseline and the change in the same run, on the same data. A stored baseline from another day is not used: on SIFT-1M, the same exact-search code measured 38.1 ms on one day and 71.3 ms three days later, because of other load on the machine ([lesson L20](lessons-learned.md)).
- **Variants in turn.** Reports that compare loops or filters run each variant query by query or round by round, so that a change of machine load affects all variants ([lesson L30](lessons-learned.md)).
- **Checked metric code.** The Java ranking metrics match `pytrec_eval` on all 300 SciFact queries, with a tolerance of 1e-9 per query ([metrics-crosscheck.md](../benchmarks/reports/metrics-crosscheck.md)).
- **Judged queries only.** Search quality uses only queries that have relevance judgments in the test split ([lesson L32](lessons-learned.md)).
- **Negative results stay in.** A result that is worse than the baseline is reported with its cause.

### Measures

| Measure | Meaning | Used for |
|---|---|---|
| recall@10 (tie-aware) | The fraction of the true 10 nearest neighbors that a search returns. A result counts when its score is at least the true 10th score, because SIFT has duplicate vectors (ann-benchmarks rule). | Approximate search, int8, filters |
| nDCG@10 | Quality of the top 10 results against graded human judgments | Keyword, vector, and hybrid search on BEIR |
| P@1, recall@10 | How often the first result is relevant; the fraction of relevant documents in the top 10 | Search over HTTP |
| p50, p95 | Median and 95th-percentile latency of one query, one thread, warm page cache | All speed reports |
| QPS | Queries per second with closed-loop clients | HTTP load test |

### Environment

Apple M5 laptop, 10 CPUs, 16 GB. The JVM runs with `--add-modules jdk.incubator.vector` unless a report says otherwise. Each report records the JVM, the operating system, the heap, and the parameters. CI checks correctness, not latency.

## Results

### Approximate search (HNSW)

Report: [hnsw.md](../benchmarks/reports/hnsw.md). 1,000 queries, `M = 16`, `efConstruction = 100`. Speedup = exact p50 / HNSW p50, measured in the same run.

| Data set | efSearch | recall@10 | p50 | Speedup |
|---|---|---|---|---|
| SIFT-1M (128 d, L2) | 40 | 0.961 | 1.81 ms | 18.5 |
| SIFT-1M | 160 | 0.996 | 2.69 ms | 12.4 |
| GloVe-100 (1,183,514 vectors, angular) | 80 | 0.885 | 2.92 ms | 10.7 |
| GloVe-100 | 320 | 0.962 | 5.67 ms | 5.5 |
| FiQA-768 (BGE-base, cosine) | 40 | 0.977 | 1.40 ms | 13.0 |

GloVe needs a larger `efSearch` than SIFT for the same recall. A larger `M` is not measured yet.

### Filtered search and the metadata index

Report: [metadata-index.md](../benchmarks/reports/metadata-index.md). SIFT-1M, 300 queries, filter `bucket < p` on an indexed field, with the index and without it, on the same collection. Median p50 of three runs of each strategy.

| Filter keeps | Exact scan, no index | AUTO, index | Speedup |
|---|---|---|---|
| 1% | 32.98 ms | 0.51 ms | 65 |
| 2% | 32.41 ms | 0.97 ms | 33 |
| 10% | 30.92 ms | 9.49 ms | 3.3 |
| 50% | 30.90 ms | 4.68 ms (graph) | 6.6 |
| 90% | 30.73 ms | 3.03 ms (graph) | 10 |

Recall@10 is the same with and without the index at each point. The index helps most for selective filters; above 15%, `AUTO` uses the graph. [ADR-0004](adr/0004-approximate-index.md) has the full table.

### Relevance: keyword, vector, and hybrid search

Report: [hybrid-beir.md](../benchmarks/reports/hybrid-beir.md). BGE-base embeddings (768 d), test queries with judgments. nDCG@10:

| Data set | Queries | Vector | Keyword (BM25) | RRF k = 60, equal weights | Default: k = 10, keyword weight 0.4 |
|---|---|---|---|---|---|
| SciFact | 300 | 0.743 | 0.668 | 0.719 | **0.757** |
| NFCorpus | 323 | 0.374 | 0.307 | 0.368 | **0.379** |
| FiQA | 648 | 0.407 | 0.234 | 0.354 | **0.408** |

- The standard setting (k = 60, equal weights) is worse than vector search on all three sets.
- The default was selected on two data sets and checked on the third. It is better than vector search on all three, by 0.001 to 0.014.
- BM25 on FiQA gives 0.234 here and 0.236 in the BEIR paper.

Over HTTP, on the collections loaded through the web UI (`scripts/eval/http_search_check.py`):

| Data set | Queries | Vector P@1 | Keyword P@1 | Hybrid P@1 |
|---|---|---|---|---|
| SciFact | 300 | 0.623 | 0.543 | 0.633 |
| NFCorpus | 323 | 0.477 | 0.433 | 0.514 |

### Int8 quantization

Report: [int8-quantization.md](../benchmarks/reports/int8-quantization.md). 200,000 rows, 1,000 queries, warm page cache.

| Data set | float32 recall@10 | int8, no rerank | int8, rerank of 4 × k | float32 p50 | int8 p50 |
|---|---|---|---|---|---|
| SIFT (L2) | 0.9999 | 0.9736 | 1.0000 | 6.15 ms | 4.62 ms |
| GloVe (cosine) | 1.0000 | 0.9476 | 0.9991 | 6.18 ms | 4.47 ms |

With cold reads (pages dropped before each query, [cold-read.md](../benchmarks/reports/cold-read.md)), int8 is 2.7 to 2.8 times faster than float32 and reads 3.8 times fewer bytes.

### Writes and keyword speed

| Change | Before | After | Report |
|---|---|---|---|
| Background compaction: longest upsert wait during a SIFT-1M load | 380.8 s | 0.55 s | [write-stall.md](../benchmarks/reports/write-stall.md) |
| Keyword search on FiQA, p50 (term pruning and `ORDER BY rank`) | 49.4 ms | 16.6 ms, same nDCG@10 on 3 sets | [keyword-pruning.md](../benchmarks/reports/keyword-pruning.md) |
| Int8 scan at 768 dimensions, 100,000 rows | 71.8 ms (v0.3.0 loop) | 11.5 ms (Vector API) | [scan-kernels.md](../benchmarks/reports/scan-kernels.md) |
| Writes with durability per interval | — | about 95,000 records/s | [write-throughput.md](../benchmarks/reports/write-throughput.md) |

### HTTP load test

Report: [load-test.md](../benchmarks/reports/load-test.md). BEIR FiQA (57,638 documents, 768 d) over HTTP; client and server on one machine.

| Operation | 1 client | 16 clients | 64 clients |
|---|---|---|---|
| Vector search (QPS) | 24.6 | 221.5 | 220.7 |
| Keyword search (QPS) | 9.2 | 51.2 | 48.5 |
| Hybrid search (QPS) | 6.7 | 44.5 | 42.5 |

Before keyword search moved to read-only connections, 8 clients reached only 7.0 QPS. Virtual threads gave the same throughput within 3%, so they stay off.

## Results by learning outcome

The plan names four learning outcomes ([plan.md](plan.md), section 1). This section gives the results for each one.

### 1. Cost and speed from the core data structures

| Data structure | Effect | Cost | Report |
|---|---|---|---|
| HNSW graph in each segment | SIFT-1M: recall@10 0.961 at 1.81 ms, 18.5 times faster than exact search | Level-0 graph of 126.7 MB beside 512 MB of float32 vectors; build time in the background merges | [hnsw.md](../benchmarks/reports/hnsw.md) |
| Metadata index in each segment | A 1% filter on SIFT-1M: 0.51 ms against 32.98 ms (65 times) | 1.27 to 2.80 s at open to build the index for 1,000,000 rows and one field | [metadata-index.md](../benchmarks/reports/metadata-index.md) |
| Immutable segments with background merges | Longest write wait during a SIFT-1M load: 0.55 s against 380.8 s | Merge work in the background, and disk space for the new file until the merge commits | [write-stall.md](../benchmarks/reports/write-stall.md) |
| Inverted index (FTS5) with pruned common terms | FiQA keyword p50: 16.6 ms against 49.4 ms, with the same nDCG@10 | None measured | [keyword-pruning.md](../benchmarks/reports/keyword-pruning.md) |

### 2. Graph-based and clustering-based indexes

Report: [ivf-hnsw.md](../benchmarks/reports/ivf-hnsw.md). Both indexes on the same data in one run, one thread; p50 at about the same recall@10.

| Data | Recall@10 | HNSW | IVF | Index size, HNSW against IVF |
|---|---|---|---|---|
| SIFT-1M | 0.955 to 0.961 | 1.20 ms | 1.51 ms | 132.0 MB against 1.20 MB |
| SIFT-1M | 0.986 to 0.988 | 1.65 ms | 2.90 ms | |
| GloVe-100 | 0.88 | 2.75 ms | 1.67 ms | 156.2 MB against 1.05 MB |
| GloVe-100 | 0.96 to 0.97 | 9.03 ms | 5.78 ms | |
| FiQA-768 | 0.977 | 1.82 ms | 1.82 ms | 7.61 MB against 1.81 MB |

The graph is faster on SIFT, and the lists are faster on GloVe, where the graph with `M = 16` needs a large `efSearch`. The lists cost little memory, because the segment stores its rows in list order and the index holds only the centroids. Building the lists took 275 s against 302 s on SIFT-1M and 282 s against 583 s on GloVe-100, but 23 s against 15 s on FiQA-768. HNSW stays the default; [ADR-0004](adr/0004-approximate-index.md) decision 9 tells when to use IVF.

### 3. Smaller embeddings

| Storage | Bytes per 128-d vector in the scan | recall@10, SIFT | recall@10, GloVe | p50, SIFT (warm) | Cold p50 |
|---|---|---|---|---|---|
| float32 | 512 | 0.9999 | 1.0000 | 6.15 ms | Baseline |
| int8, no rerank | 128 | 0.9736 | 0.9476 | — | — |
| int8, float32 rerank of 4 × k (default) | 128 | 1.0000 | 0.9991 | 4.62 ms | 2.7 to 2.8 times faster |

The float32 vectors stay in the segment for the rerank, so int8 reduces the bytes that a search reads, not the disk use ([int8-quantization.md](../benchmarks/reports/int8-quantization.md), [cold-read.md](../benchmarks/reports/cold-read.md)).

Product quantization against int8 and float32, full datasets, one run ([pq-quantization.md](../benchmarks/reports/pq-quantization.md)); p50 with the default rerank of 4 × k:

| Data | Scan bytes per row: float32, int8, PQ | recall@10: int8, PQ | p50: float32, int8, PQ |
|---|---|---|---|
| SIFT-1M | 512, 128, 32 | 1.0000, 0.9763 | 30.91, 22.57, 29.95 ms |
| GloVe-100 | 400, 100, 25 | 0.9997, 0.8508 | 31.88, 25.44, 26.31 ms |
| FiQA-768 | 3,072, 768, 192 | 1.0000, 0.9990 | 11.35, 7.07, 18.20 ms |

PQ reads 4 times fewer bytes than int8, but it is not faster when the data is in memory, because each row needs one table lookup per sub-vector in a scalar loop, and int8 uses SIMD integer products. Its recall is lower, most on GloVe-100. Int8 stays the recommended quantization ([ADR-0005](adr/0005-quantization.md) decision 8). Fewer dimensions are in the backlog.

### 4. When you do not need a vector database

Exact search with no index is the baseline of every report:

| Data | Rows | Exact search p50 | Report |
|---|---|---|---|
| SIFT-1M, in-memory array (Phase 0) | 1,000,000 × 128 | 71.5 ms | [phase1-baseline.md](../benchmarks/reports/phase1-baseline.md) |
| SIFT-1M, durable collection, same run | 1,000,000 × 128 | 68.2 ms | [phase1-baseline.md](../benchmarks/reports/phase1-baseline.md) |
| FiQA-768, durable collection | 57,638 × 768 | 18.2 ms | [hnsw.md](../benchmarks/reports/hnsw.md) |
| Scan loop, int8 with the Vector API | 100,000 × 768 | 11.5 ms | [scan-kernels.md](../benchmarks/reports/scan-kernels.md) |

Against NumPy, FAISS, and this service, on the same SIFT rows in one run, one thread ([no-vectordb.md](../benchmarks/reports/no-vectordb.md), [ADR-0013](adr/0013-baselines-without-a-database.md)); p50 and recall@10:

| Rows | Exact: FAISS flat, NumPy, Java array, core library | FAISS HNSW, `efSearch` 100 | Core library HNSW, `efSearch` 100 | HTTP service |
|---|---|---|---|---|
| 10,000 | 0.12, 0.15, 0.36, 0.34 ms | 0.07 ms, 0.999 | 0.09 ms, 0.995 | 1.01 ms, 0.995 |
| 100,000 | 1.25, 2.17, 3.57, 3.74 ms | 0.17 ms, 0.994 | 0.46 ms, 0.998 | 1.76 ms, 0.998 |
| 1,000,000 | 12.55, 16.76, 37.05, 33.03 ms | 0.22 ms, 0.974 | 2.55 ms, 0.991 | 2.53 ms, 0.991 |

- Up to 100,000 vectors, an exact scan in memory takes at most a few milliseconds at recall 1.0: no index and no database are needed for speed.
- At 1,000,000 vectors, an index is needed. FAISS HNSW (one graph) is 12 to 14 times faster than this project's per-segment graphs, at lower recall.
- FAISS exact search is 2.6 to 3.0 times faster than the Java scan. The HTTP API adds about 1 ms per query.
- A database is needed for what a library does not give: writes that survive a crash, updates and deletes, metadata filters, keyword and hybrid search, and access from other processes. [ADR-0013](adr/0013-baselines-without-a-database.md) has the feature table and the guide.

## Negative and open results

- Equal-weight RRF with k = 60 is worse than vector search on all three BEIR sets.
- Int8 without rerank loses 1.6 to 2.3 points of recall@10 against a float query, because the query is rounded to 8 bits.
- Post-filtering has the lowest p50 from 2% selectivity up, but a p95 up to 62 ms, so the planner does not use it.
- Without the metadata index, at 5% selectivity, the exact scan is faster than the graph (31.6 against 36.3 ms), so the 3% limit of `AUTO` for a sampled filter is low for SIFT-1M.
- A query in a benchmark loop is faster or slower depending on the kind of query before it (lesson L35).
- FAISS exact search is 2.6 to 3.0 times faster than the Java scan, and FAISS HNSW with one graph is 12 to 14 times faster than per-segment graphs at 1,000,000 rows (ADR-0013).

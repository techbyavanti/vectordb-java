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

Report: [metadata-index.md](../benchmarks/reports/metadata-index.md). SIFT-1M, 300 queries, filter `bucket < p` on an indexed field. Each query runs the filter with the index and without it, on the same collection.

| Filter keeps | No index (AUTO) | Index (AUTO) | Speedup |
|---|---|---|---|
| 1% | 35.9 ms | 1.32 ms | 27 |
| 2% | 36.5 ms | 2.55 ms | 14 |
| 10% | 26.3 ms | 9.96 ms | 2.6 |
| 50% | 5.67 ms | 4.75 ms | 1.2 |
| 90% | 3.27 ms | 3.51 ms | 0.9 |

Recall@10 is the same with and without the index at each point. The index helps most for selective filters. [ADR-0004](adr/0004-approximate-index.md) has the full table and one open item.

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

## Negative and open results

- Equal-weight RRF with k = 60 is worse than vector search on all three BEIR sets.
- Int8 without rerank loses 1.6 to 2.3 points of recall@10 against a float query, because the query is rounded to 8 bits.
- Post-filtering has the lowest p50 from 2% selectivity up, but a p95 up to 62 ms, so the planner does not use it.
- In the metadata-index run, AUTO with the index is slower than EXACT with the index at 5% and 10% selectivity, although both run the same scan. The cause is not found yet.

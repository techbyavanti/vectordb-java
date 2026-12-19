# Design decisions

This document summarizes the main technical decisions, the alternatives, and the trade-offs. Each decision has an Architecture Decision Record (ADR) in [adr/](adr) with the full comparison of open-source designs and the measured result. The ADRs are the source of truth; this summary links to them.

For the code structure, see [ARCHITECTURE.md](ARCHITECTURE.md).

## Method

Each decision follows the same steps:

1. Read how two or three mature systems solve the problem, for example Lucene, LevelDB, RocksDB, hnswlib, Qdrant, Weaviate, Chroma, or Elasticsearch.
2. Write the comparison and the decision in an ADR.
3. Measure the decision against its baseline in the same run, and write the result in the ADR.

An ADR shows only the current decision. Git keeps the history.

## Summary

| # | Decision | Main alternative | Trade-off | ADR |
|---|---|---|---|---|
| 1 | Write-ahead log, SQLite manifest, and immutable segment files | A manifest log with a `CURRENT` file (LevelDB) or `segments_N` files (Lucene) | One SQLite transaction commits the segment list and the record locations together. Two durable stores need one ordering rule: the records table is never ahead of the forced log. | [0001](adr/0001-persistence-design.md) |
| 2 | Compaction in the background, with carried deletes | Merges under the writer lock | The longest write wait on SIFT-1M fell from 380.8 s to 0.55 s. The merge commit needs extra rules for writes made during the merge. | [0001](adr/0001-persistence-design.md) |
| 3 | SQLite for metadata and records, keyed by ID | An embedded key-value store; PostgreSQL | SQLite gives transactions, FTS5 keyword search, and schema migrations in one dependency, without a server. It allows one writer for each collection. | [0003](adr/0003-metadata-store-sqlite.md) |
| 4 | HNSW graph in each large segment file by default; IVF lists as an option, with the rows in list order | A copy of each vector per list (FAISS, pgvector); product quantization | HNSW: recall@10 0.961 at 18.5 times faster than exact on SIFT-1M. IVF: 1.6 to 1.7 times faster than HNSW at the same recall on GloVe-100, slower on SIFT-1M, and an index 4 to 149 times smaller. Each merge builds a new index. | [0004](adr/0004-approximate-index.md) |
| 5 | A filter planner that selects an exact scan or the graph from the selectivity | Always filter in the graph; post-filtering | The planner follows the faster strategy at each measured selectivity. Post-filtering had the lowest p50 but a p95 up to 62 ms. | [0004](adr/0004-approximate-index.md) |
| 6 | An in-memory metadata index per segment, for fields named at creation | Index every field (Weaviate); SQL filters; the index in the segment file | A 1% filter is 65 times faster on SIFT-1M. Each open builds the index again (1.27 to 2.80 s for 1,000,000 rows). | [0004](adr/0004-approximate-index.md) |
| 7 | Int8 per-dimension scalar quantization with float32 rerank; product quantization as an option | One range for all dimensions (Lucene, Qdrant); PQ codes at every flush; 4-bit PQ with SIMD lookups | Int8: scanned data 4 times smaller with recall within 1 point. PQ: 16 times smaller, but not faster when the data is in memory, and lower recall (0.851 on GloVe-100 with the default rerank). The segment keeps the float32 vectors for the rerank. | [0005](adr/0005-quantization.md) |
| 8 | One FTS5 keyword index and weighted RRF (k = 10, keyword weight 0.4) | A separate Lucene index; equal-weight RRF with k = 60 | No second durable store. The weights were measured on three BEIR sets; equal-weight RRF lost to vector search on all three. | [0006](adr/0006-keyword-index-and-hybrid-fusion.md) |
| 9 | Java 25 (LTS), a JDK-only core with one driver dependency | More libraries in the core | The core stays small and auditable. Features such as the HNSW index and the scan kernels are written in the project. | [0007](adr/0007-java-stack.md) |
| 10 | Error Prone, NullAway, ArchUnit, Spotless, and a zero-warning build | Checkstyle, SpotBugs, Checker Framework | Compile-time checks with fast builds. Some rules need code review. | [0008](adr/0008-code-standards-and-static-analysis.md) |
| 11 | HTTP API under `/v1` with Problem Details and an API key | gRPC; GraphQL (Weaviate); the Qdrant filter syntax | JSON over HTTP is enough for the measured loads. The resource layout follows Qdrant; the filter syntax follows Chroma. | [0009](adr/0009-http-api.md) |
| 12 | Scan kernels: integer int8 products, and a Vector API path loaded at run time | The Vector API as a requirement; a native library | The int8 scan is faster than float32 on warm data. The JVM needs `--add-modules jdk.incubator.vector` for the fast path. | [0010](adr/0010-scan-kernels.md) |
| 13 | A React web UI served by the service at `/ui/`, on the same origin | Its own container with CORS; UI files in the server JAR | No CORS settings, and the Maven build stays JDK-only. The UI needs Node only to build. | [0011](adr/0011-web-ui.md) |
| 14 | A Playwright browser test in CI against the Docker image, with a CDP watch of every request | Puppeteer with Vitest; Cypress; a mocked API on the development server | The test checks the image that users run and fails on any failed request. CI downloads Chromium, and only Chromium is tested. | [0012](adr/0012-browser-test-in-ci.md) |
| 15 | NumPy and FAISS as baselines, in one run with the core library and the service | hnswlib (no wheel); USearch; a Java index library | Up to 100,000 vectors, an exact scan needs no database; FAISS is 2.6 to 3.0 times faster at exact search; the database adds durability, updates, filters, keyword search, and an API. | [0013](adr/0013-baselines-without-a-database.md) |
| 16 | MIT license | Apache 2.0 | Short and permissive. MIT has no express patent grant; Apache 2.0 has one. | [0002](adr/0002-license-mit.md) |

## Decisions in more detail

### Storage: a log first, immutable files after

A write is safe when its log frame is forced to disk. Everything after that (the records table, the memtable, the segment files) can be built again from the log. The segment files never change after they are written; a delete is a tombstone in a separate, versioned file. This design follows LevelDB, RocksDB, and Lucene. It makes crash recovery a replay and makes concurrent search simple: a search reads a fixed list of immutable files.

The SQLite manifest is the single commit point. A flush or a merge writes its new file first, then commits the manifest. A crash before the commit leaves an unlisted file, which recovery deletes. Tests stop the process at 6 named points to check each case.

### Approximate search: one graph per segment

Lucene builds one HNSW graph per segment, and this project does the same. A segment never changes, so its graph never changes, and a merge builds a new graph for the new segment. Small segments have no graph: an exact scan of a few thousand rows costs less than a graph search. The size limit (5,000 rows) was measured on three layouts.

### Filters: plan from the selectivity

A filter that keeps 1% of the rows makes a graph search visit many rows that do not match. The planner estimates the selectivity of the filter in each segment. Below a limit it scans the segment; above the limit it searches the graph and collects only matching rows. Without an index the estimate comes from a random sample of 256 rows; with the metadata index it is the exact count, and the scan scores only the matching rows. Both limits (3% for a sample, 15% with the index) are measured crossovers.

### Relevance: measure the defaults

The standard hybrid setting (RRF with k = 60 and equal weights) had a lower nDCG@10 than vector search on SciFact, NFCorpus, and FiQA. List weights, as Elasticsearch and Qdrant allow, fixed this. The weight was selected on two data sets and checked on the third, to limit overfitting. See [EVALUATION.md](EVALUATION.md).

### Service: thin layers over the core

The service has three layers: controllers (HTTP and DTOs only), services, and the core library. ArchUnit stops a controller from using a core type. One `@RestControllerAdvice` maps every error to RFC 9457 Problem Details with a stable `code`. Limits on the body size, the batch size, and `k` protect the service.

## Trade-offs that the project accepts

| Trade-off | Why it is accepted |
|---|---|
| One writer for each collection | SQLite allows one writer. Measured write throughput is about 95,000 records per second with durability per interval. |
| The service does not embed text | An embedding model is about 400 MB, or a network service. Clients send vectors; the web UI uses stored vectors for "more like this". |
| The metadata index is rebuilt at each open | A format change and a migration of old segments are not needed. The rebuild takes 1.27 to 2.80 s for 1,000,000 rows. |
| Indexed fields are fixed at creation | The setting is stored with the collection, as the metric and the storage are. |
| Single node | Replication and sharding are in the backlog of [plan.md](plan.md). |

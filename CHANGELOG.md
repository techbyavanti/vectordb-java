# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions follow [Semantic Versioning](https://semver.org/). Before 1.0.0, a minor version can change the API.

## [Unreleased]

### Added

- **IVF index** (ADR-0004 decision 9): `CollectionOptions.withIndex(IndexKind.IVF)` gives each segment of at least 5,000 rows k-means lists, with the rows in list order; `IvfOptions` sets `nprobe` (default 32) and `minRows`. Core library only; the HTTP API keeps HNSW.
- `IvfReport` (`benchmarks/reports/ivf-hnsw.md`): HNSW and IVF on the same data in one run, with recall, latency, index size, and build time.
- **Product quantization** (ADR-0005 decision 8): `VectorStorage.PQ` stores one byte per sub-vector of 4 dimensions (`PqOptions`), written by the merge thread, and reranks with float32. Core library only.
- `QuantizationReport` measures PQ beside float32 and int8 (`benchmarks/reports/pq-quantization.md`), with `--storages`, `--name`, and `--limit all`.
- `NoDatabaseReport` (ADR-0013, `benchmarks/reports/no-vectordb.md`): NumPy, FAISS, the Java array, the core library, and the HTTP service on the same rows at 10,000 to 1,000,000 vectors, with `scripts/eval/index_libraries.py`. `scripts/requirements.txt` adds `faiss-cpu` 1.16.1.

### Changed

- `LoadTestReport` and `NoDatabaseReport` share `BenchServer` to start the server JAR and call the API.
- `MetadataIndexReport` runs each filter in its own pass of all queries, because the latency of a query depended on the kind of query before it (lesson L35). New options: `--strategies` (for example three runs of each), `--percents`, `--interleave`, and `--keep` (reuse the written collection).

### Fixed

- The Phase 6 open item: `AUTO` with the metadata index is not slower than `EXACT`; the gap came from the benchmark loop. With the index, a 1% filter on SIFT-1M takes 0.51 ms against 32.98 ms without it (ADR-0004).

## [0.6.0] - 2026-12-18

Phase 6 of `docs/plan.md`: record browsing, a metadata index for filters, and a browser test in CI.

### Added

- **Scroll**: `POST /v1/collections/{name}/records/scroll` pages through the records in ID order, with `after`, `limit`, an optional filter, and `withVectors` (ADR-0009). The core library has `DurableCollection.scroll`.
- The Records page of the web UI lists the records page by page, with a filter.
- **Metadata index for filters** (ADR-0004 decision 7): name `indexedFields` when a collection is created (core `CollectionOptions.withIndexedFields`, HTTP `indexedFields`, and the UI create form). Filters from `Filters` then score only the matching rows: on SIFT-1M a filter that keeps 1% of the rows takes 1.32 ms instead of 35.9 ms, with the same results. Filtered search plans from the exact count of the index.
- `MetadataIndexReport`: filtered search with and without the index, in one run on one collection.
- **Browser test of the web UI** (ADR-0012): Playwright runs the UI flow (create, load, search, browse, delete) and a phone-width check in Chromium, and fails on any failed request or browser error. `scripts/run.sh e2e` runs it against the JAR, and `scripts/run.sh e2e --docker` against the Docker image; the CI `docker` job runs the second.

### Changed

- The CI `docker` job runs the browser test against the image, in place of the `curl` checks.

### Known limitations

- With the metadata index, the `AUTO` strategy was slower than `EXACT` at 5% and 10% selectivity in one SIFT-1M run; the cause is not known yet.
- The browser test runs only in Chromium.

## [0.5.0] - 2026-12-14

Phase 5 of `docs/plan.md`: a web UI to load, search, and manage collections.

### Added

- **Web UI** at `/ui/` (ADR-0011): collections (create, describe, flush, compact, delete), JSON Lines upload in batches with progress, vector, keyword, and hybrid search with filters and fusion settings, "more like this", records by ID, a request console in the Kibana style, and the service health and settings. React 19 and TypeScript in `vectordb-ui/`; the service serves the build from `vectordb.ui-dir` (`VECTORDB_UI_DIR`), and the Docker image includes it.
- `/actuator/info` shows the version, the durability mode, and the request limits.
- `scripts/datasets/beir_to_jsonl.py`: a BEIR set with its embeddings as JSON Lines, to load through the UI.
- `scripts/eval/http_search_check.py`: P@1 and recall@10 per search mode through the HTTP API, for a BEIR collection.

### Known limitations

- The UI does not embed text: vector search needs a stored record ("more like this") or a pasted vector; text search uses keyword mode.
- The UI shows records only by ID, because the API has no scroll endpoint.
- The browser test of the UI is manual; CI runs only the UI unit tests and the build.

## [0.4.0] - 2026-12-08

Phase 4 of `docs/plan.md`: performance of writes, keyword search, and search latency.

### Changed

- Faster scans (ADR-0010): int8 scans multiply an 8-bit query and the codes as integers, and a Vector API path (used when the JVM starts with `--add-modules jdk.incubator.vector`) speeds up float32 and int8 scoring. Int8 exact search is now 1.33 to 1.38 times faster than float32 on warm data (it was 28% to 37% slower), with the same recall at the default rerank. Without rerank (`oversample = 0`), int8 recall@10 is 1.6 to 2.3 points lower. `scripts/run.sh` and the Docker image set the flag; without it, the JVM logs one message and uses scalar loops.
- Keyword search leaves out terms that are in at least half of the records (their BM25 weight is near zero) and lets FTS5 sort the matches: FiQA keyword search is 2.98 times faster at p50, with the same nDCG@10. Schema version 3 adds an `fts5vocab` table; older databases are migrated when they open.
- Flushes no longer build HNSW graphs; the merge thread gives every segment of at least `minRows` rows a graph, and the default `minRows` is now 5,000 (was 20,000). On SIFT-1M, search at recall@10 0.961 is 2.6 times faster (0.71 ms p50); collections the size of BEIR FiQA now have graphs.
- Compactions run in the background by default (`Compaction.BACKGROUND`): writes go on while a merge builds its graph. On SIFT-1M the longest upsert wait fell from 380.8 s to 0.55 s. `Compaction.INLINE` keeps the old behavior.

### Added

- `scripts/run.sh` for build, test, the service, benchmarks, and datasets, with or without Docker; `docs/runbook.md`.
- `ScanKernelReport`, `WriteStallReport`, and `KeywordPruningReport`, which compare each change with the v0.3.0 behavior in the same run.

### Known limitations

- The Vector API is an incubator module: the JVM needs `--add-modules jdk.incubator.vector` for the fast loops, and prints a notice at start.
- Int8 search without rerank (`oversample = 0`) has 1.6 to 2.3 points lower recall@10 than in v0.3.0.
- One process owns a data directory; there is no replication.

## [0.3.0] - 2026-12-08

The first release. It contains Phases 0 to 3 of `docs/plan.md`.

### Added

- **Durable collections** (`DurableCollection`, ADR-0001): write-ahead log with CRC32C framing and group commit, SQLite records table and manifest (ADR-0003), memory-mapped immutable segments, tombstone generations, size-tiered compaction, crash recovery tested at six crash points, and searches during writes on reference-counted snapshots.
- **Durability per request or per interval** (background sync every 200 ms).
- **Int8 storage** with float32 rerank (ADR-0005): 4 times less scan data; 2.7 to 2.8 times faster when the vectors are read from disk.
- **HNSW graph per large segment** (ADR-0004): recall@10 0.961 at 18.5 times faster than exact search on SIFT-1M.
- **Filtered search** with an AUTO strategy: exact scan below 3% sampled selectivity, in-graph filtering above it.
- **Keyword search** (one FTS5 index, BM25) on a pool of read-only connections, and **hybrid search** with weighted Reciprocal Rank Fusion (ADR-0006). Defaults (k = 10, keyword weight 0.4) set by BEIR SciFact, NFCorpus, and FiQA.
- **HTTP service** `vectordb-server` (ADR-0009): Spring Boot 4.2, collections, records, search in three modes with JSON filters, RFC 9457 errors with stable codes, API key, request limits, OpenAPI, health probes, graceful shutdown.
- **Docker image** (non-root, health check) and a compose file with a data volume.
- **Evaluation and benchmarks**: dataset loaders, ranking metrics checked against `pytrec_eval`, JMH benchmarks, and reports under `benchmarks/reports/` (exact baseline, quantization, cold reads, write throughput, HNSW, filtered search, hybrid search, HTTP load test).

### Known limitations

- Keyword search with many common words is slow on large collections (about 107 ms per query on FiQA), because FTS5 scores every match.
- Graph builds stop writes while they run (256 s to write SIFT-1M).
- One process owns a data directory; there is no replication.

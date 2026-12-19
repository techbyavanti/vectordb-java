# vectordb (Java): Project Plan

Last updated: 2026-12-16 (see §10, Change log)

## 1. Goal

A general-purpose, open-source (MIT) vector database written in Java 25 (LTS). It runs as an embedded library and as a Spring Boot service. It is not tied to any one use case.

The project has four phases: foundations (Phase 0), storage, search, and service. Each phase closes known gaps and adds agreed features.

### Learning outcomes

The project shows four things about retrieval. Each row names the measured evidence, or the work that is still open. `docs/EVALUATION.md` has the numbers.

| Outcome | Status | Evidence | Open work |
|---|---|---|---|
| Save cost and raise speed through the core retrieval data structures | Done | HNSW per segment: SIFT-1M recall@10 0.961 at 18.5 times the speed of exact search. Metadata index: a 1% filter 65 times faster. Background merges: longest write wait from 380.8 s to 0.55 s. The level-0 graph of SIFT-1M is 126.7 MB beside 512 MB of float32 vectors (ADR-0001, ADR-0004) | None |
| Compare graph-based and clustering-based indexes | Done | HNSW and IVF on the same data in one run (`ivf-hnsw.md`): HNSW is faster at the same recall on SIFT-1M up to 0.99; IVF is 1.6 to 1.7 times faster on GloVe-100; equal on FiQA-768 at 0.977. The IVF index is 4 to 149 times smaller, and its build was 2.1 times faster on GloVe-100 (ADR-0004 decision 9) | None |
| Shrink embeddings with little loss of accuracy | Done for int8 and PQ | Int8 codes are 4 times smaller than float32 in the scan. Recall@10 with a float32 rerank of 4 × k: 1.0000 (SIFT) and 0.9991 (GloVe); without the rerank, 1.6 to 2.3 points lower. Cold reads 2.7 to 2.8 times faster. PQ codes are 16 times smaller than float32, but warm search is not faster than int8 and recall with the same rerank is lower (0.976 SIFT-1M, 0.851 GloVe-100, 0.999 FiQA-768; `pq-quantization.md`). The disk use grows, because the float32 vectors stay for the rerank (ADR-0005) | Backlog: fewer dimensions (for example a Matryoshka model); cold reads with PQ; 4-bit PQ with SIMD lookups |
| Know when you do not need a vector database | Done | On SIFT at 10,000, 100,000, and 1,000,000 rows, one thread, one run (`no-vectordb.md`, ADR-0013): every exact scan takes 0.12 to 3.74 ms up to 100,000 rows at recall 1.0; at 1,000,000 an index is needed (exact 12.6 to 37.1 ms). FAISS exact is 2.6 to 3.0 times faster than the Java scan, and FAISS HNSW 12 to 14 times faster than the per-segment graphs at lower recall. A database adds durability, updates, filters, keyword search, and an API, at about 1 ms per query over HTTP | None |

## 2. Current State

Done:
- Metrics: cosine, dot product, and L2.
- Flat row-major vector storage with blocked scoring. Scoring does not copy vectors per query.
- Upsert (all-or-nothing batch), get, delete (tombstones), and exact top-k search with a min-heap.
- Metadata filters: equality, `in`, numeric comparisons, `and`, and `or`.
- Maven multi-module build (`vectordb-core`, `vectordb-eval`, `vectordb-bench`) with JUnit 5, Error Prone, NullAway, ArchUnit, Spotless, Enforcer, and JaCoCo. `mvn verify` passes with zero warnings, and the compiler fails the build on any warning. CI on JDK 25 is green.
- JDK-only checks: 37 checks pass at `--release 25`.
- Evaluation library: fvecs/ivecs, ann-benchmarks, and BEIR loaders; recall@k (by ID and tie-aware), nDCG@10, MRR, recall@100. The metrics match `pytrec_eval` on BEIR SciFact (300 queries, max difference 8e-17). Report: `benchmarks/reports/metrics-crosscheck.md`.
- Exact-search baseline (single thread, k = 10, 1,000 queries after 200 warm-up queries, Apple M5, JDK 26 runtime, bytecode level 25). Report: `benchmarks/reports/exact-baseline.md`.

  | Dataset | Rows | Dim | Metric | recall@10 (ties) | p50 ms | p95 ms | QPS |
  |---|---|---|---|---|---|---|---|
  | Gaussian (synthetic) | 50,000 | 128 | cosine | 1.000 | 1.74 | 1.78 | 573 |
  | SIFT | 1,000,000 | 128 | L2 | 1.000 | 38.1 | 38.9 | 26 |
  | GloVe | 1,183,514 | 100 | cosine | 1.000 | 32.1 | 34.1 | 31 |

  These numbers set the Phase 2 target "p50 at least 10 times lower than exact". The exact scan is limited by memory bandwidth, and on 2026-12-07 the same code took 71.5 ms on SIFT-1M under other machine load (lesson L20). So Phase 2 measures exact search in the same run as the index, and compares the two.
- Git repository initialized and pushed to a private GitHub repository.
- Phase 1 durable collection (`DurableCollection`):
  - Write-ahead log: framed with header and payload CRC32C, group commit (one `force` per drain), replay that drops only a torn last frame. Durability per request (default) or per interval (background drain every 200 ms, point-in-time replay after a crash). Write throughput: 258 records/s per request with batch size 1 (one 3.8 ms `force` each), 72,394 with batch size 1,000, and about 95,000 per interval. Report: `benchmarks/reports/write-throughput.md`.
  - `collection.db` (SQLite): settings, records table, and manifest. Idempotent replay by sequence number, binary metadata that keeps Java types. The manifest transaction is the only commit point of a flush.
  - Memtable of 10,000 IDs (default) that flushes to an immutable segment. Segment files are memory-mapped with `MemorySegment` (no 2 GiB limit), with a CRC32C footer checked at open. Deletes and updates of flushed IDs are tombstones in deleted-rows generations.
  - Size-tiered compaction (Lucene `TieredMergePolicy` rules) that rewrites only its input segments.
  - Recovery after a crash, tested at six crash points (flush and compaction) with fault injection.
  - Thread-safe: searches use reference-counted snapshots and run during writes, flushes, and compactions.
  - Int8 storage (per-dimension ranges, float32 rerank): recall@10 within 1 point of float32 on SIFT and GloVe, 4 times less scan data, but slower than float32 when the data is in memory. Report: `benchmarks/reports/int8-quantization.md`.
  - JMH: a mapped segment scans at the same speed as a heap array (3.01 vs 3.07 ms, 100,000 x 128). Report: `benchmarks/reports/segment-scan.md`.
  - SQLite commit points use `F_FULLFSYNC` on macOS (`fullfsync=ON`); records-table batches do not sync, because the WAL replays them.
  - 109 core tests pass, including a check of every truncation point and every changed byte of the log and segment files.
- Phase 2 search (ADR-0004, ADR-0006):
  - HNSW graph per segment of at least 5,000 rows (built by the merge thread), stored in the segment file. SIFT-1M: recall@10 0.961 at 18.5 times faster than exact. Reports: `benchmarks/reports/hnsw.md`, `hnsw-768.md`.
  - Filtered search with the AUTO strategy (exact scan or in-graph filter, from a sampled selectivity). Report: `benchmarks/reports/filtered-search.md`.
  - Keyword search (one FTS5 index, BM25) and hybrid search (weighted RRF, k = 10, keyword weight 0.4). Report: `benchmarks/reports/hybrid-beir.md`.
  - 135 core tests pass.

Not done (open gaps):

| # | Gap | Closed in |
|---|---|---|
| G1 | No approximate index. Search scans every record. | Closed in Phase 2: an HNSW graph in each large segment, filtered search, and hybrid search |
| G2 | Per-query copy of candidate vectors | Closed. The current core scores blocks in place. Keep it closed for mmap segments (Phase 1). |
| G3 | Deleted rows stay in memory until a rewrite | Closed in Phase 1: deleted-rows files, and compaction drops deleted rows |
| G4 | A checkpoint rewrites every live vector | Closed in Phase 1: a flush writes only the memtable to a new segment |
| G5 | All vectors must fit in memory. A Java array holds at most about 2^31 elements. | Closed in Phase 1: segments are memory-mapped (`MemorySegment`, no 2 GiB limit) and read from disk when not cached; int8 cuts cold-read time by 2.7 to 2.8 times |
| G6 | No network API | Closed in Phase 3: `vectordb-server`, HTTP API with authentication (ADR-0009) |
| G7 | No persistence yet (write-ahead log, segments, manifest) | Closed in Phase 1: `DurableCollection` |
| G8 | No concurrency model. `VectorCollection` is not thread-safe. | Closed in Phase 1: `DurableCollection` is thread-safe; searches run during writes, flushes, and compactions |
| G9 | No relevance evaluation data. Benchmarks use random vectors and no judged queries. | Closed in Phase 0: SIFT, GloVe, and BEIR SciFact are loaded and measured. |
| G10 | `VectorRecord` has no text field, but keyword search needs one. | Closed in Phase 1: optional `text` on `VectorRecord` |

## 3. Scope

- In scope: int8 quantization with float32 rerank (Phase 1), BM25 hybrid search (Phase 2), Spring Boot API (Phase 3).
- Backlog: learned embedding models, fewer dimensions (for example a Matryoshka model), example applications, a larger `M` for data like GloVe (measured: recall@10 0.885 at `efSearch` 80), post-filtering with an in-graph fallback (measured: lowest p50 but p95 up to 62 ms), replication. Phase 4 holds the write stall, keyword search speed, the latency floor, and faster scans. Phase 6 holds record browsing, a metadata index for filters, and a browser test in CI. Phase 7 holds the IVF index, product quantization, and the report of when a vector database is not needed.
- Dependencies: the core code uses only JDK packages; its one runtime dependency is the SQLite JDBC driver (`org.xerial:sqlite-jdbc`, from Phase 1). JSpecify annotations are compile-time only. Phase 0 adds JUnit 5, ArchUnit, JMH, Error Prone, and NullAway (build and test only), and Jackson in `vectordb-eval`. Phase 3 adds Spring Boot.

## 4. Phases

### Phase 0: Foundations (P12)

Status: done (2026-12-05). All work items and acceptance checks pass, including CI on JDK 25.

Every acceptance criterion in Phases 1 and 2 is a measurement, so the measuring tools come first.

Work items:
1. Maven build with JUnit 5. Move `CoreChecks` into JUnit tests. Keep `scripts/test.sh` for offline runs.
2. GitHub Actions on JDK 25: `mvn -B verify`.
3. JMH benchmark module. Port `ExactBench` to it.
4. Dataset loaders: `.fvecs` / `.ivecs` (SIFT), HDF5-exported ann-benchmarks sets, and BEIR (corpus, queries, qrels). A script downloads datasets. They are never committed.
5. Evaluation library: recall@k against exact ground truth, nDCG@10, MRR@10, recall@100. Reports as JSON and Markdown under `benchmarks/reports/`.
6. Re-measure the exact baseline on SIFT-1M and GloVe-100 (full datasets).
7. Code standards and static analysis (ADR-0008, `docs/engineering-standards.md`): Google Java Style through google-java-format (Spotless), Error Prone, NullAway with JSpecify, ArchUnit, Maven Enforcer, JaCoCo.
8. Tie-aware ANN recall (ann-benchmarks rule). SIFT has duplicate vectors: by ID, exact search scores 0.9989 on SIFT, because 11 of 1,000 queries have exact distance ties at rank 10.

Acceptance:
- CI is green on JDK 25.
- The build has zero warnings with all checks in item 7 turned on.
- The exact baseline is recorded for at least two real datasets.
- The Java metrics match `pytrec_eval` on every query of one BEIR dataset (tolerance 1e-9), and the BM25 run used for the check is near the published BM25 nDCG@10. Result: pass on SciFact (0.687 against 0.665 published).

### Phase 1: Storage engine and quantization (closes G3, G4, G5, G7, G8, G10)

Status: done (2026-12-07). Research done (ADR-0001). Done: items 1 (WAL, with both durability modes), 2 (records table), 3 (memtable), 4 (segments), 5 (tombstones), 6 (updates across segments), 7 (memory-mapped reads), 8 (manifest), 10 (compaction), 9 (int8 quantization), 11 (recovery), 12 (concurrency), and 13 (text field). `DurableCollection` joins them. Its results match brute force (three metrics, many flushes and compactions, updates, deletes, reopen). Crash tests pass at six crash points: after the WAL `force`, after the segment write, before and after the flush commit, and after the compaction write and commit. A test shows that a compaction writes only one new file and leaves other segments unchanged. Four reader threads search during 300 writes with many flushes and compactions, and never see a stale version; a pinned snapshot keeps its segment files until it is released. Durability "per interval" is done (research in ADR-0001: Elasticsearch, PostgreSQL, RocksDB), and the write-throughput benchmark reports both modes. Finding from that benchmark: SQLite on macOS did not flush the drive cache at commit (`fullfsync` off), so a manifest commit was not safe from a power loss; fixed at no throughput cost (ADR-0003, lesson L18). Int8 acceptance met on SIFT and GloVe (200,000 rows): recall@10 with rerank 0.9999 and 0.999 against float32 0.9999 and 1.000, scan data 4 times smaller; but latency is 28% to 37% higher than float32 with a warm cache, because the scalar int8 loop is slower (JMH). Cold reads (full SIFT-1M and GloVe, pages dropped from the page cache before each query): int8 is 2.7 to 2.8 times faster than float32 and reads 3.8 times fewer bytes (`benchmarks/reports/cold-read.md`). Results match brute force on 100,000 vectors with default options and "per interval" durability. Phase 1 report (`benchmarks/reports/phase1-baseline.md`, Phase 0 measured in the same run): durable float32 p50 is 0.95 times the in-memory scan on SIFT-1M (68.2 against 71.5 ms) and 0.94 times on GloVe; int8 is 1.20 and 1.29 times. A review of the Phase 1 diff found 10 issues, all fixed with tests (lesson L19).

Work items:
1. **Write-ahead log (WAL)** (P3). Append-only binary files, one per memtable. One frame per write batch: a header with its own CRC32C (magic, length, first sequence number), the payload, and a payload CRC32C. Group commit: a drain forces the WAL one time for all batches since the last drain, then applies them to the records table (one transaction) and the memtable. Durability setting: per request (default; each write drains) or per interval (a background drain every `syncInterval`, default 200 ms; reads of the records table, flushes, compactions, and close drain first). On replay, a torn last frame is dropped. Any other bad frame fails the open, except in the newest WAL file after a "per interval" open, which replays to the first bad frame (point-in-time). WAL files are deleted after the flush commit, never truncated.
2. **Records table** (P4). SQLite, keyed by record ID: newest version (metadata in binary with exact types, text, sequence number, or a delete mark) and the location of the newest flushed version (segment, row, sequence number). Written in one transaction per batch, only after the WAL `force` of that batch, so the table is never ahead of the WAL. WAL replay rewrites rows idempotently. Rows with an older flushed version are the pending tombstones, so recovery rebuilds them with one query.
3. **Memtable.** The in-memory collection becomes the memtable, with float32 vectors. At 10,000 records it is frozen, a new memtable and WAL file start, and the frozen memtable flushes to a segment.
4. **Segments.** One immutable file per segment: float32 vectors aligned at 4096 bytes, norms, sequence numbers, record IDs, and metadata (with int8 storage, also the int8 codes in the same file). Header and CRC32C footer, as in Lucene.
5. **Tombstones** (P1). Generation-numbered files per segment (`seg_N.del_G`). A delete or update writes a new generation. The manifest names the live generation. Nothing is modified in place.
6. **Updates across segments** (P2). The newest sequence number for an ID wins. An upsert or delete of an ID in a flushed segment adds a pending tombstone, committed with the next flush. The memtable shadows segment rows by ID at search time.
7. **Memory-mapped reads.** `FileChannel.map` into a `MemorySegment` for each segment, with no 2 GiB limit (ADR-0007). Scan cost equals a heap array (JMH).
8. **Manifest.** SQLite (`journal_mode=WAL`, `synchronous=FULL`): active segments, tombstone generations, the last flushed sequence number, and the collection generation. New files and the directory are forced before the manifest transaction. The manifest transaction is the only commit point for a flush or a compaction. It also sets record locations.
9. **Int8 quantization** (ADR-0005, P10). Per-dimension ranges from quantiles (0.1% and 99.9%) of at most 25,000 sampled rows, with clipping (FAISS `RS_quantiles`, Lucene sampling). Search scores int8 codes one block at a time with the decode folded into the query, then reranks the top `k * oversample` candidates (default 4) with float32. Float32 vectors stay in the segment. A per-collection setting, fixed at creation.
10. **Incremental compaction.** Size-tiered, after Lucene `TieredMergePolicy`: tiers by live rows with the memtable limit as floor, 8 segments of one tier per merge, and a segment with more than 20% deleted rows rewritten alone. Rewrites only the selected segments and drops tombstoned rows. Runs after each flush and on request.
11. **Recovery.** Read the manifest, delete segment files it does not list, delete fully flushed WAL files, and replay the other WAL files.
12. **Concurrency** (P5). One writer at a time per collection (a writer lock). A search takes a short read lock to score the memtable and acquire an immutable snapshot (segment list, deleted rows, pending tombstones), then scores the segments without a lock. Flush freezes the memtable and starts a new one. A removed segment is unmapped and deleted after the last snapshot using it is released.
13. **Text field** (P13). Optional `text` on `VectorRecord`, stored in the WAL and the records table (not in segments). `get` returns it from the memtable or the records table.

Acceptance:
- Results match brute force on 100,000 vectors (float32). Done: `DurableCollectionTest.matchesBruteForceOn100kVectors`.
- Int8: the scanned vector data is 4 times smaller than float32. With rerank, recall@10 is within 1 point of float32 exact. Report recall without rerank too, and the oversample factor used. Tested on data whose dimensions have different ranges and on a real dataset.
- Crash tests cover: a crash during flush, a crash during compaction, a crash after the manifest commit but before the old WAL file is deleted, and a crash between the WAL `force` and the records-table write.
- A compaction run rewrites only its input segments (a test counts the files written).
- An upsert of an ID in a flushed segment returns only the new version: before flush, after flush, and after recovery.
- Searches running during flush and compaction return correct results, and no file is deleted while a snapshot uses it.
- Write throughput with group commit is reported for batch sizes 1, 100, and 1,000. Done: `benchmarks/reports/write-throughput.md` (both durability modes).
- A benchmark is recorded against the Phase 0 baseline. Done: `benchmarks/reports/phase1-baseline.md`, with Phase 0 measured in the same run, and `benchmarks/reports/cold-read.md`.

### Phase 2: Approximate search and hybrid search (closes G1)

Status: done (2026-12-07). All work items and acceptance checks pass. Item 1 (HNSW, ADR-0004: hnswlib, Lucene, and JVector compared): graphs in segment files. SIFT-1M (`benchmarks/reports/hnsw.md`, exact search in the same run): recall@10 0.961 at 18.5 times faster than exact (`efSearch` 40), 0.985 at 15.7 times (80), 0.996 at 12.4 times (160). GloVe-100 is harder: 0.885 at `efSearch` 80, 0.962 at 320 (5.5 times). FiQA-768 (BGE embeddings, graphs from 5,000 rows, `hnsw-768.md`): 0.977 at 13.0 times (40), 0.991 at 8.0 times (80). Item 2 (filtered search, ADR-0004 decision 6): AUTO scans exactly below 3% sampled selectivity and filters in the graph above it; on SIFT-1M it takes 72.6 ms at 1%, 22.7 ms at 10%, and 7.2 ms at 90%, against about 70 ms for exact, with recall@10 of at least 0.993 (`filtered-search.md`). Items 3 to 5 (ADR-0006): one FTS5 index kept in step by triggers, BM25 checked against a hand-computed reference, text and metadata commit together (crash test), weighted RRF, three query modes. Item 6, hybrid (`hybrid-beir.md`): equal-weight RRF with k = 60 is worse than vector search alone on SciFact, NFCorpus, and FiQA; the measured default (k = 10, keyword weight 0.4) is better than vector alone on all three by 0.001 to 0.014 nDCG@10. Costs found: rows without graphs set a latency floor (about 1.3 ms on SIFT-1M), graph builds stall writes (256 s to write SIFT-1M), and keyword search is slow for long queries on FiQA (51.8 ms at depth 400). All are in the backlog.

Work items:
1. **HNSW graph** per segment (ADR-0004). Parameters: `M`, `efConstruction`, `efSearch`. Built by the merge thread, never in a flush. Segments below the size threshold (default: 5,000 rows) are searched exactly (P8).
2. **Filtered search** (P7). Three strategies, chosen per segment by filter cardinality: exact search over the filtered rows, in-graph filtering, and post-filtering with oversampling. Thresholds are set by measurement and recorded in ADR-0004.
3. **BM25 keyword search** (P6). One FTS5 index over all records, including memtable records, keyed by record ID. Score from FTS5 `bm25()`, negated so that higher is better. Deletes remove FTS rows in the same transaction as the records-table change.
4. **Weighted Reciprocal Rank Fusion (RRF)** for hybrid results. Defaults from the BEIR measurement: k = 10, vector weight 1, keyword weight 0.4. Each list contributes its top `candidateK` (default 100).
5. **Query modes:** `vector`, `keyword`, and `hybrid`.
6. **Benchmarks** (P9, P11).
   - ANN: SIFT (128, L2), GloVe-100 (angular), and one 768-d text-embedding set. Recall-vs-QPS curves, build time, and memory.
   - Hybrid: BEIR SciFact, NFCorpus, and FiQA with one fixed embedding model (BAAI/bge-base-en-v1.5, precomputed offline). nDCG@10 and recall@100 per mode. Sweep RRF `k`, `candidateK`, and the keyword weight. The hand-built three-type query set (`benchmarks/hybrid-smoke`) is a smoke test.

Acceptance:
- Recall@10 (tie-aware, ann-benchmarks rule) is at least 0.95 at 1M vectors (SIFT), with p50 at least 10 times lower than exact search measured in the same run. Report the result either way. If missed, decide between tuning and an optional native library, and record it in ADR-0004.
- Filtered-search recall and latency are reported for filters that keep 1%, 10%, 50%, and 90% of records.
- The BM25 scores match a hand-computed reference on a small corpus.
- Text and metadata commit together (a crash test covers this).
- Hybrid results are reported per dataset and mode. The plan does not assume hybrid wins every dataset.

### Phase 3: Service, release, and documentation (closes G6)

Status: done (2026-12-08). All work items and acceptance checks pass; released as `v0.3.0`. The HTTP API is in ADR-0009 (Qdrant, Chroma, and Weaviate compared): Spring Boot 4.2.0, `/v1/collections/...` with create, list, describe, delete, upsert, get, delete records, search (`vector`, `keyword`, `hybrid`, Chroma-style filters), flush, and compact; Problem Details with 16 error codes; API key in `X-API-Key`; limits on body size, batch size, and `k`; OpenAPI at `/v3/api-docs` and `/swagger-ui.html`. Docker: multi-stage image, non-root user, health check, compose file with a data volume; CI builds the image and waits for the health check. Load test on BEIR FiQA (`benchmarks/reports/load-test.md`): vector search 221 QPS at 16 clients, keyword 51 QPS, hybrid 45 QPS; virtual threads gave no gain and stay off. The load test found that keyword search was serialized by the writer lock; it now runs on read-only connections (ADR-0006, lesson L25). "Rebuild index" is not an endpoint: graphs are built at flush and compaction, and the HNSW settings are fixed per service.

Work items:
1. **Spring Boot application** (`vectordb-server` module) on Java 25 with Spring Web MVC, following the Spring Boot rules in `docs/engineering-standards.md`.
2. **Endpoints:** health (Spring Boot Actuator, liveness and readiness), collections (create, list, delete), records (upsert, get, delete), search (mode, text, filter), maintenance (flush, compact, rebuild index), and stats.
3. **Validation** with Bean Validation. Errors use RFC 9457 Problem Details with the extension fields `code` and `errors` (a list of `field` and `message`).
4. **Authentication.** API key in a request header, read from an environment variable, compared in constant time, enforced by a Spring Security filter.
5. **Limits:** request body size, batch size, and `k`.
6. **OpenAPI** documentation (springdoc), served at `/swagger-ui` and `/v3/api-docs`.
7. **Docker:** multi-stage build, non-root user, health check, and a compose file with a data volume.
8. **Load test** and report under `benchmarks/reports/`.
9. **Release** `v0.3.0`.

Acceptance:
- Spring MockMvc or WebTestClient tests cover every endpoint, every error code, and authentication failure.
- `docker compose up` starts the service, and the health endpoint returns OK.
- GitHub Actions builds and tests the project on JDK 25.

### Phase 4: Performance of writes, keyword search, and search latency (v0.4.0)

Status: done (2026-12-08); released as `v0.4.0`. Scope chosen by the owner on 2026-12-08 from the measured backlog costs. Item 1 done: compactions run in the background with carried deletes (ADR-0001 decision 10); on SIFT-1M the longest upsert wait fell from 380.8 s to 0.55 s (690 times), with the same recall (`benchmarks/reports/write-stall.md`). Item 2 done: keyword search leaves out terms in at least half of the records and sorts with `ORDER BY rank`; FiQA keyword p50 49.4 ms to 16.6 ms (2.98 times), with the same nDCG@10 on SciFact, NFCorpus, and FiQA (`benchmarks/reports/keyword-pruning.md`, ADR-0006). Item 3 done: flushes write no graph, and the merge thread gives every segment of at least `minRows` rows a graph (default now 5,000, as Qdrant indexes plain segments); SIFT-1M at `efSearch` 40 is 2.6 times faster at the same recall (0.71 against 1.86 ms), and FiQA-768 with default settings reaches recall@10 0.977 at 12.9 times faster than exact (`benchmarks/reports/hnsw-min-rows.md`). Item 4 done (ADR-0010; Lucene, Qdrant, FAISS, and JVector compared): one `VectorKernels` interface for the inner loops, with a scalar version and a Vector API version that is used when the JVM reads `jdk.incubator.vector`; int8 scans multiply an 8-bit query and the codes as integers. Round-robin in one JVM (`benchmarks/reports/scan-kernels.md`): the int8 scan is 1.36 to 2.00 times faster than float32 with scalar loops and 1.44 to 1.59 times with the Vector API, and the Vector API float32 scan is 2.16 to 3.54 times faster than scalar; JMH shows the same ratios (`segment-scan.md`). Exact search on 200,000 rows: int8 p50 4.62 ms against float32 6.15 ms on SIFT, with recall@10 unchanged at the default rerank (1.0000 and 0.9991); without rerank, recall is 1.6 to 2.3 points lower (`int8-quantization.md`).

Work items:
1. **Writes without a stall.** Build HNSW graphs and run compactions outside the writer lock, so that upserts continue during a graph build. Commit the result under the lock only. Measured cost in v0.3.0: writes stop during each build; writing SIFT-1M takes 256 s.
2. **Faster keyword search.** Top-k pruning for `OR` queries with common terms. Measured cost: about 107 ms per FiQA query over HTTP, 51 QPS at 16 clients; a typical query matches 56,891 of 57,638 documents.
3. **Lower search latency.** Graphs for small segments or fewer small segments, and graphs for collections the size of FiQA (57,638 rows, no graphs with the defaults). Measured cost: about 1.3 ms latency floor on SIFT-1M from 40,000 rows without graphs.
4. **Faster scans.** Integer dot products for int8 codes and a SIMD path for float32 scans (the Vector API is still an incubator module; ADR-0007 decision 5). Measured cost: int8 scans are slower than float32 scans when the data is in memory (ADR-0005).

Acceptance (each measured against the v0.3.0 behavior in the same run, lesson L20):
- Item 1: during a SIFT-1M load, the longest upsert wait is at least 10 times shorter than with builds under the writer lock; recall and the crash tests are unchanged.
- Item 2: FiQA keyword p50 at least 2 times lower, with nDCG@10 within 0.005 of the current value on SciFact, NFCorpus, and FiQA.
- Item 3: FiQA-768 with default settings reaches recall@10 of at least 0.95 at least 5 times faster than exact search; the SIFT-1M p50 at `efSearch` 40 is lower than before at the same recall.
- Item 4: the int8 scan is faster than the float32 scan on warm data (JMH), with unchanged results.

### Phase 5: Web UI (after Phase 4)

Status: done (2026-12-08); released as `v0.5.0` (2026-12-14). Requested by the owner on 2026-12-08: a simple React UI to try the search, load different collections, search them, and do all operations, similar to the Elasticsearch tools. ADR-0011 compares the Qdrant web UI, elasticvue, and the Kibana Console. `vectordb-ui/` (React 19, Vite 8, TypeScript; `react` and `react-dom` are the only runtime dependencies) is served by `vectordb-server` at `/ui/` from `vectordb.ui-dir`, on the same origin as the API, so no CORS settings are needed. All seven items are done. A headless Chrome run on 2026-12-08, with an API key, did these steps: create a collection, upload BEIR SciFact (5,183 records with 768-d vectors, `scripts/datasets/beir_to_jsonl.py`) through the Load page, keyword search, "more like this" (the clicked record came first with score 1.0000), hybrid search, a bad filter (message shown), a record with its vector, a console request, and the Service page; no horizontal scroll at 390 px. That run found one defect (`/favicon.ico` behind the API key gave 401; fixed, lesson L31). SciFact and NFCorpus were then loaded through the UI, and `scripts/eval/http_search_check.py` measured search over HTTP on the test queries with judgments: hybrid has the best P@1 on both (SciFact 0.633 against vector 0.623 and keyword 0.543; NFCorpus 0.514 against 0.477 and 0.433). Tests: 15 Vitest tests for the parsing and batching logic, and `WebUiTest` for the open UI path, the redirect, and `/actuator/info`. CI has a `ui` job, and the Docker job checks `/ui/`.

Work items:
1. **Collections:** list, create (dimension, metric, storage), describe (settings, record count), delete with a confirmation.
2. **Load data:** upload records as JSON Lines (ID, vector, metadata, text) in batches, with progress; load a prepared dataset (for example BEIR SciFact with its embeddings).
3. **Search:** vector, keyword, and hybrid modes; `k`; a filter editor in the ADR-0009 syntax; fusion settings; results with scores and metadata. "More like this": search with the vector of a result.
4. **Records:** get by ID, view the vector, metadata, and text; delete.
5. **Maintenance:** flush and compact; health and settings of the service.
6. **Request console:** send any API request and see the JSON response, as in Kibana Dev Tools.
7. **Delivery:** a React app (Vite, TypeScript) in `vectordb-ui/`, served by `vectordb-server` at `/ui/`; `scripts/run.sh start` builds it when npm is present, and the Docker image builds it in a Node stage. It sends the API key.

Decisions (ADR-0011):
- No embedding model: text search uses keyword mode; vector search uses "more like this" or a pasted vector. `scripts/datasets/beir_to_jsonl.py` also writes each BEIR query with its vector.
- Same origin: the service serves the UI files; the API key stays in `sessionStorage` and is sent with each `/v1` request.

### Phase 6: Record browsing, metadata index, and a browser test (v0.6.0)

Status: done (2026-12-16); released as `v0.6.0` (2026-12-18). Scope chosen by the owner on 2026-12-14, after the `v0.5.0` release, from the backlog and the limits in ADR-0011. Item 1 done (ADR-0009; Qdrant, Weaviate, and Chroma compared): `DurableCollection.scroll` and `POST /v1/collections/{name}/records/scroll` page through the records in ID order with keyset paging (`after`, `limit + 1` read); tests check every page against a sorted model over many flushes and compactions, with a filter, and during writes. Over HTTP, a scroll of SciFact returns all 5,183 records once, in ID order, in 6 pages of 1,000 (0.17 s). The Records page lists records page by page; a headless Chrome run checked next, previous, open, an empty filter result, and 390 px width. Item 2 done (ADR-0004 decision 7; Qdrant, Weaviate, Milvus, and Lucene compared): collections name `indexedFields` at creation; each segment builds an in-memory index (value to rows for strings and booleans, sorted numbers for ranges) on first use, in advance at open and after merges; `Filters` answers from it with an exact or superset bit set. On SIFT-1M (`benchmarks/reports/metadata-index.md`, both filters in one run on one collection), a 1% filter takes 1.32 ms against 35.9 ms without the index (27 times), with the same recall; the scan of index rows is used at every selectivity, and `AUTO` uses it below 15% (measured crossover between 15% and 20%). The open with the index build takes 1.48 s. That run measured `AUTO` slower than `EXACT` with the index at 5% and 10%; Phase 7 item 1 found the cause in the benchmark loop (lesson L35). Item 3 done (ADR-0012; elasticvue, the Qdrant web UI, Grafana, and Kibana compared, and Playwright, Puppeteer, and Cypress): `@playwright/test` 1.65.2 runs two tests in `vectordb-ui/e2e/` against a new service with an API key: the flow (key prompt, create with an indexed field, load 25 records, keyword search, "more like this" with score 1.0000, a filter on the indexed field, a bad filter, pages forward and back, delete a record, delete the collection) and a 390 px check of every page. A CDP session records every response of 400 or more, every failed request, and every page and console error. `scripts/run.sh e2e` runs the tests against the JAR, or against the Docker image with `--docker`, which the CI `docker` job uses. Mutation check: without the empty icon, both tests fail with `401 /favicon.ico`. Finding: the Playwright headless shell does not request the icon, and Playwright's request events do not show the request of full Chromium either; only CDP shows it (lesson L34).

Work items:
1. **Scroll endpoint:** page through the records of a collection in ID order, with an optional filter, in the core library and as `POST /v1/collections/{name}/records/scroll`. The Records page of the UI lists records page by page. Research first: the scroll and cursor APIs of Qdrant, Weaviate, and Chroma.
2. **Metadata index for filters:** index metadata fields, so that a filtered search finds the matching rows without a decode of the metadata of each row. Research first: Qdrant payload indexes, Lucene doc values and points, and the Milvus scalar index.
3. **Browser test in CI:** a CI job that runs the UI flow of lesson L31 in a browser. Research first: Playwright, Puppeteer, and Cypress, compared in an ADR before a new dependency.

Acceptance:
- Item 1: a scroll over all pages returns each live record once, in ID order, with and without a filter, also during writes, flushes, and compactions (test against the records written). The UI lists records page by page.
- Item 2: on SIFT-1M with a filter that keeps 1% of the records, filtered exact search is at least 5 times faster than now (72.6 ms), with the same results; results are unchanged for all filters (test against brute force).
- Item 3: CI runs the UI flow (create, load, search, records, delete) in a browser on each push, and fails on a defect such as the favicon 401 of lesson L31.

### Phase 7: Retrieval trade-offs: IVF, product quantization, and when a vector database is not needed (v0.7.0)

Status: done (2026-12-18). Scope chosen by the owner on 2026-12-18, after the `v0.6.0` release: the open item of Phase 6 and three items that close the open work of the learning outcomes in section 1. Item 1 done (2026-12-18): `AUTO` and `EXACT` run the same scan of the index rows below 15%, and the gap came from the benchmark. The report ran the indexed filter and the opaque filter query by query in turn; with `AUTO`, the opaque filter was a graph search, with `EXACT` a full scan. With the two filters in separate passes, and each strategy run three times (lesson L35), `AUTO` is within 7% of the faster of `EXACT` and `IN_GRAPH` at 7 of 8 selectivities; at 50%, its median is 12% higher than `IN_GRAPH`, which runs the same graph search, and the three runs overlap. The repeated run also gives a 1% filter 65 times faster with the index (0.51 against 32.98 ms) and shows that, without the index, the 3% limit for a sampled filter is low for SIFT-1M (ADR-0004). Item 2 done (2026-12-18; pgvector, FAISS, Milvus, and LanceDB compared in ADR-0004): `IndexKind.IVF` gives each segment of at least 5,000 rows `round(sqrt(rows))` k-means lists (FAISS defaults, spherical for cosine and dot product); the merge writes the rows in list order, so a list is a block scan and the index holds only the centroids; `nprobe` (default 32) lists are read per segment. Tests check exact results with every list read (three metrics, filters), the records after the reorder, and carried deletes through a paused merge; two mutation checks fail the tests. `IvfReport` (`ivf-hnsw.md`): HNSW is faster at the same recall on SIFT-1M up to 0.99 (1.20 against 1.51 ms at 0.96); IVF is 1.6 to 1.7 times faster on GloVe-100 (5.78 against 9.03 ms at 0.96 to 0.97); equal on FiQA-768 at 0.977. The IVF index is 1.05 to 1.81 MB against 7.6 to 156 MB of graph (lesson L36). Item 3 done (2026-12-18; FAISS, JVector, Weaviate, and Qdrant compared in ADR-0005): `VectorStorage.PQ` with one byte per 4-dimension sub-vector and 256 centroids per sub-vector, written by the merge thread; a test checks that a code scores exactly as its decoded vector, and a full rerank matches brute force for all three metrics. `QuantizationReport --limit all` (`pq-quantization.md`): PQ scans 4 times fewer bytes than int8, but warm search was 1.33 times slower on SIFT-1M, equal on GloVe-100, and 2.6 times slower on FiQA-768; recall@10 with the default rerank 0.976, 0.851, and 0.999; the write with codebooks took 4 to 17 times longer. Int8 stays the recommended quantization (lesson L37). Item 4 done (2026-12-18; FAISS, hnswlib, and USearch compared in ADR-0013): `NoDatabaseReport` runs NumPy and FAISS (`scripts/eval/index_libraries.py`, `faiss-cpu` 1.16.1), the Java array, the core library, and the HTTP service on the same SIFT rows at 10,000, 100,000, and 1,000,000 in one run, one thread (`no-vectordb.md`). Up to 100,000 rows, every exact scan takes 0.12 to 3.74 ms at recall 1.0; at 1,000,000, exact takes 12.6 to 37.1 ms. FAISS exact is 2.6 to 3.0 times faster than the Java scan; FAISS HNSW (one graph) is 12 to 14 times faster than the per-segment graphs at 1,000,000 rows, at lower recall (0.22 ms at 0.974 against 2.55 ms at 0.991); HTTP adds about 1 ms. ADR-0013 has the feature table and the guide (lesson L38). Phase 7 done.

Work items:
1. **`AUTO` with the metadata index:** find why `AUTO` with the index was slower than `EXACT` with the index at 5% and 10% selectivity (ADR-0004), and fix it.
2. **IVF index:** a clustering index (k-means centroids, inverted lists, `nprobe` lists searched per query), measured against HNSW. Research first: FAISS `IndexIVFFlat`, pgvector `ivfflat`, Milvus IVF, and LanceDB IVF.
3. **Product quantization:** PQ codes (sub-vectors, one codebook of 256 centroids for each, table lookups at query time), with a float32 rerank, measured against int8 and float32. Research first: FAISS `IndexPQ`, JVector, Weaviate, and Qdrant.
4. **When a vector database is not needed:** one report that compares a NumPy brute-force scan, the Java in-memory array of Phase 0, an index library (FAISS or hnswlib), the core library (`DurableCollection`), and the HTTP service at 10,000, 100,000, and 1,000,000 vectors. Research first: the index libraries, compared in an ADR before a new Python dependency.

Acceptance:
- Item 1: the cause is found and recorded as a lesson. In one run of `MetadataIndexReport`, `AUTO` is at most 10% slower than the faster of `EXACT` and `IN_GRAPH` at each selectivity, with the same recall.
- Item 2: with `nprobe` equal to the number of lists, IVF results match brute force (test). One report measures IVF and HNSW in the same run on SIFT-1M, GloVe-100, and FiQA-768: recall@10 against latency, build time, and memory. The ADR records which index to use for which data.
- Item 3: the PQ distance of a code equals the exact distance to its decoded vector (test). One report measures PQ, int8, and float32 in the same run on SIFT-1M, GloVe-100, and FiQA-768: bytes per vector, recall@10 with and without the rerank, and latency.
- Item 4: one report with latency (p50, p95), recall@10, load or build time, and memory for each option and size, measured in one run on one machine, and a table of the features that each option gives (durability, filters, keyword search, updates, an API). `docs/EVALUATION.md` gives the guide that follows from the measurements.

## 5. Build and CI

- Build tool: Maven. `maven.compiler.release` = 25.
- Local checks without Maven: `scripts/test.sh` (defaults to release 25; `JAVA_RELEASE` overrides it).
- CI: GitHub Actions with `actions/setup-java` on JDK 25. Runs `mvn -B verify`. The `ui` job runs the UI unit tests and build; the `docker` job builds the image and runs the browser test against it (ADR-0012).
- JUnit 5 and JMH are added in Phase 0.

## 6. Timeline (estimate, part-time)

| Phase | Estimate |
|---|---|
| 0. Foundations | 1 to 2 weeks |
| 1. Storage engine and quantization | 6 to 8 weeks (includes P1 to P5 and the crash tests) |
| 2. Approximate and hybrid search | 6 to 7 weeks |
| 3. Service and release | 2 to 3 weeks |

## 7. Decisions

| ID | Decision | Status |
|---|---|---|
| ADR-0001 | Persistence: WAL, records table, memtable, segments, tombstone generations, manifest, snapshots | Accepted |
| ADR-0002 | License: MIT | Accepted |
| ADR-0003 | Metadata store: SQLite through JDBC, records keyed by ID | Accepted |
| ADR-0004 | Approximate index: HNSW per segment, filtered search with AUTO strategy | Accepted |
| ADR-0005 | Quantization: int8 per-dimension scalar with float32 rerank | Accepted |
| ADR-0006 | Keyword index (one FTS5 index) and hybrid fusion (weighted RRF, k = 10, keyword weight 0.4) | Accepted |
| ADR-0007 | Java 25 (LTS) stack, modules, JDK-only core code with one driver dependency, Spring Boot service | Accepted |
| ADR-0008 | Code standards and static analysis | Accepted |
| ADR-0009 | HTTP API of the service: resources, filters, Problem Details, API key, limits, Spring Boot 4.2 | Accepted |
| ADR-0010 | Scan kernels: integer int8 products, optional Vector API path selected at run time | Accepted |
| ADR-0011 | Web UI: React app served by the service at `/ui/`, same origin, API key in `sessionStorage` | Accepted |
| ADR-0012 | Browser test of the web UI in CI: Playwright, full Chromium, CDP problem watch, run against the Docker image | Accepted |
| ADR-0013 | Baselines without a database: NumPy and FAISS (`faiss-cpu` 1.16.1) in the report of when a vector database is not needed | Accepted |

## 8. Proposals (review of 2026-12-04)

Each proposal keeps its ID after a decision. Accepted proposals are folded into §4 and the ADR named. Rejected proposals stay here with the reason.

| ID | ADR | Proposal | Why | Status |
|---|---|---|---|---|
| P1 | 0001 | Generation-numbered tombstone files, named in the manifest. Nothing modified in place. | ADR-0001 said segment files are never modified, but also that a delete changes the bitmap. In-place rewrites are not crash-safe. | Accepted 2026-12-04 (by default, no objection) |
| P2 | 0001 | WAL sequence numbers. The manifest stores the last flushed one. Replay skips older records. Pending tombstones for updated IDs. The memtable shadows segments by ID. | Updates to flushed IDs were undefined. Old versions could come back. | Accepted 2026-12-04 (by default, no objection) |
| P3 | 0001 | Binary WAL framing (length, CRC32C, payload) and group commit. | Torn and corrupt records cannot be told apart without a checksum. A `force` per record caps write throughput. | Accepted 2026-12-04 (by default, no objection) |
| P4 | 0003, 0006 | SQLite records keyed by ID, written at upsert (one transaction per batch, after the WAL append, idempotent on replay). Flush commits locations and the manifest. | Resolves the conflict between ADR-0003 and ADR-0006, and allows one keyword index. | Accepted 2026-12-04 (owner) |
| P5 | new | One writer per collection, reference-counted reader snapshots, deferred file deletion. | G8. Needed for the service. | Accepted 2026-12-04 (by default, no objection) |
| P6 | 0006 | One FTS5 index for all records. No separate in-memory BM25 scorer. | Two scorers with different IDF give scores that cannot be merged in keyword mode. | Accepted 2026-12-04 (follows from P4) |
| P7 | 0004 | Exact search over filtered rows for selective filters. Measure at 1%, 10%, 50%, 90%. | Graph search fails on very selective filters. | Accepted 2026-12-04 (by default, no objection) |
| P8 | 0004 | Small segments searched exactly. HNSW built at compaction. | A graph per 10,000-record flush costs build time for little gain. | Accepted 2026-12-04 (by default, no objection) |
| P9 | 0004 | Real ANN datasets, recall-vs-QPS curves, stronger latency target. | Random vectors misstate HNSW behavior. | Accepted 2026-12-04 (by default, no objection) |
| P10 | 0005 | Quantile ranges with clipping. Keep float32 on disk and rerank int8 candidates. | Outliers waste the 8-bit range. Rerank restores recall. Disk is about 1.25 times float32. | Accepted 2026-12-04 (owner) |
| P11 | 0006 | BEIR evaluation with judgments. RRF sweeps. | Hybrid claims need judged relevance. | Accepted 2026-12-04 (by default, no objection) |
| P12 | plan | Phase 0 foundations. | Acceptance criteria are measurements. | Accepted 2026-12-04 (owner) |
| P13 | 0006 | Optional `text` field on `VectorRecord` in Phase 1. | G10. | Accepted 2026-12-04 (by default, no objection) |

## 9. Open Items

- Phase 0 latency numbers come from JDK 26 on the development machine. CI on JDK 25 confirms the build and tests, not latency.

## 10. Change log

How this file is kept current: every decision, change of scope, or new finding updates this plan and the ADR it touches in the same change. Proposals get an ID in §8 and keep it after a decision. ADR status lines change only when a decision is made.

| Date | Change |
|---|---|
| 2026-12-04 | Plan imported into the repository. |
| 2026-12-04 | Staff review: added G8 to G10, Phase 0 (proposed), proposals P1 to P13, the change-log process. G2 marked closed. Git open item closed (repository is on GitHub, private). Baseline caveats noted. |
| 2026-12-04 | Owner decisions: P4, P10, P12 accepted. Java target changed from 27 to 25 (LTS) in ADR-0007, `pom.xml`, `scripts/test.sh` and `README.md`. Other proposals accepted by default (no objection). All accepted proposals folded into §4. Phase 1 estimate set to 6 to 8 weeks. Int8 acceptance changed to "scanned data 4 times smaller, recall within 1 point with rerank". |
| 2026-12-04 | ADRs rewritten to show only the current decision. Phase 0 started. |
| 2026-12-04 | Phase 0: modules, JUnit 5, CI workflow, JMH, dataset loaders, evaluation library, metric cross-check (pass), exact baseline on SIFT-1M and GloVe. Code standards and ADR-0008 added. Tie-aware recall added after finding duplicate-vector ties in SIFT. Phase 2 errors use RFC 9457 Problem Details; health uses Actuator. |
| 2026-12-05 | Phase 0 done. First CI run on JDK 25 is green (build, static analysis, tests, JDK-only checks). |
| 2026-12-05 | Added `docs/lessons-learned.md` (Phase 0 lessons L1 to L9). |
| 2026-12-05 | Phase 1 started. ADR-0001 compares LevelDB, RocksDB, and Lucene. Changes from that research: WAL frame header has its own CRC; one WAL file per memtable, deleted after flush (no truncation); file headers and CRC footers; directory sync before the manifest commit; SQLite `synchronous=FULL`; Lucene-style tiered compaction thresholds. |
| 2026-12-05 | WAL implemented (item 1). Frame header has an operation count (24 bytes). Found one Error Prone warning in Phase 0 code that `mvn -q` had hidden; fixed it, and the compiler now fails the build on any warning. |
| 2026-12-06 | Records table implemented (item 2). ADR-0003 compares Chroma's SQLite schema. Decisions: binary metadata (JSON loses Integer/Long types), write the records table only after the WAL `force`, schema migrations by `user_version`, native-access flag for the driver. `sqlite-jdbc` 3.54.1.0 has FTS5 and JSON. |
| 2026-12-06 | `docs/lessons-learned.md` uses the STARR format (Situation, Task, Action, Result, Reflection). |
| 2026-12-06 | Segment file, deleted-rows files, and mapped reads implemented (items 4, 5, 7). Segments map into `MemorySegment` (no 2 GiB chunks), store metadata for in-place filters, and align vectors at 4096 bytes (Lucene). JMH: mapped scan equals heap scan (3.01 vs 3.07 ms, 100k x 128). |
| 2026-12-06 | README, §2 Current State, ADR-0007 title, and engineering standard 8 now state the Phase 1 status and the one core runtime dependency (SQLite driver). |
| 2026-12-06 | Manifest, memtable, updates across segments, and recovery implemented (items 3, 6, 8, 11) in `DurableCollection`. Records table changed: it keeps the location of the newest flushed version and a mark for deleted IDs until their tombstone commits, so recovery rebuilds pending tombstones (ADR-0001, ADR-0003, lesson L14). Crash tests with fault injection at four points. G4 and G7 closed. |
| 2026-12-06 | Compaction implemented (item 10): `CompactionPolicy` with Lucene's tier rules, copy of rows with pending tombstones, two compaction crash points. A test counts the files a compaction writes. G3 closed. |
| 2026-12-06 | Concurrency implemented (item 12): writer lock, immutable snapshots published with the memtable under one read-write lock, reference-counted segments. "One writer thread" became "one writer at a time" (a lock); a thread is needed only for durability "per interval", which is still open. G8 closed. |
| 2026-12-06 | Text field implemented (item 13): optional `text` on `VectorRecord` and in the in-memory collection; it survives flush, reopen, and compaction. G10 closed. |
| 2026-12-06 | Int8 quantization implemented (item 9). ADR-0005 rewritten with a comparison of Lucene, FAISS, and Qdrant; codes stored in the segment file (not a second file); default oversample 4 from the measurement. Finding: int8 is slower than float32 with a warm cache (compute-bound scalar loop); integer dot products or the Vector API are the next step (backlog). |
| 2026-12-07 | Durability "per interval" implemented (item 1). ADR-0001 compares Elasticsearch, PostgreSQL, and RocksDB. Writes drain in groups; a background thread drains every 200 ms; the newest WAL file replays point-in-time after a "per interval" open. Write-throughput report added (batch sizes 1, 100, 1,000; both modes). Finding: SQLite commits on macOS did not flush the drive cache; commit points now use `fullfsync=ON` and `synchronous=FULL`, records-table batches `NORMAL` (ADR-0003, lesson L18). |
| 2026-12-07 | Code review of the Phase 1 diff: 10 issues fixed (among them a silent-loss path in point-in-time replay, now a records-table check; early flushes in "per interval" mode; `k * oversample` overflow; old collections without a storage setting). Lesson L19. |
| 2026-12-07 | Phase 1 done. 100,000-vector brute-force test; cold-read report (int8 2.7 to 2.8 times faster cold); Phase 1 report against Phase 0 measured in the same run (durable float32 0.94 to 0.95 times the in-memory p50). The Phase 0 numbers of 2026-12-04 were not reproducible under later machine load (71.5 against 38.1 ms on SIFT-1M), so all comparisons now run both sides in one run, and the Phase 2 target is relative (lesson L20). |
| 2026-12-07 | Phase 2 started. HNSW per segment (ADR-0004 rewritten with hnswlib, Lucene, and JVector compared; graph section in the segment file; package `dev.vectordb.index` with an ArchUnit rule). Keyword search with an FTS5 contentless-delete table and triggers (schema version 2), RRF hybrid search, and the three query modes (ADR-0006 rewritten with Elasticsearch, Qdrant, Weaviate, and Chroma compared; the FTS5 `bm25()` formula read from the SQLite source). |
| 2026-12-07 | HNSW SIFT-1M result: the Phase 2 recall and latency target is met (0.961 at 17.4 times, 0.985 at 14.6 times, 0.996 at 11.0 times faster than exact in the same run). Default `efSearch` 100. Small segments without graphs (latency floor) and graph build time (write stall) recorded as the next costs. |
| 2026-12-07 | Recovery bug fixed: an empty WAL file left by an open without writes was kept when unflushed data existed, so the third open in a row failed. Recovery now deletes WAL files with no frames; regression test added (ADR-0001 decision 11, lesson L21). |
| 2026-12-07 | Filtered search done (item 2): EXACT, IN_GRAPH, and POST_FILTER strategies; AUTO set by the SIFT-1M measurement (exact below 3% sampled selectivity, in-graph above). A fixed-stride selectivity sample aliased with periodic data and was replaced with a seeded random sample (lesson L22). |
| 2026-12-07 | Hybrid results (item 6): BEIR SciFact, NFCorpus, and FiQA with BAAI/bge-base-en-v1.5 (`benchmarks/reports/hybrid-beir.md`). Equal-weight RRF with k = 60 is worse than vector search alone on all three (nDCG@10 −0.006 to −0.052). Weighted RRF added (Elasticsearch and Qdrant compared); the default is now k = 10 with keyword weight 0.4, better than vector alone on all three (+0.001 to +0.014). Hand-built smoke set added. The 768-d ANN set is the FiQA corpus embeddings (lesson L23). |
| 2026-12-07 | ANN results (item 6): SIFT-1M, GloVe-100, and FiQA-768 in one run (`hnsw.md`, `hnsw-768.md`). GloVe needs `efSearch` 320 for recall@10 0.96. FiQA-768 has no graphs with the default `minRows` (segments of 10,000 rows), so it was also measured with `minRows` 5,000. Phase 2 done: all acceptance checks pass. |
| 2026-12-07 | Code-quality pass (open-closed principle, single responsibility). Option types moved out of `DurableCollection` into their own files (`CollectionOptions`, `HnswOptions`, `FusionOptions`, `VectorStorage`, `Durability`, `FilterStrategy`). `Metric` carries its behavior (`prepare`, `isDistance`); no metric checks are left in the core. Each filter strategy is a `GraphFilter` class held by its enum constant; segment search is in `SegmentSearch`, segment writes for flush and compaction in `NewSegment`, schema migrations in `SchemaMigrations` (version = number of migrations). `DurableCollection` went from 1,794 to about 1,090 lines. `Hit` now copies its metadata; every public type states its thread safety. Rules added to `docs/engineering-standards.md` and `CLAUDE.md`. |
| 2026-12-07 | Phase 3 items 1 to 8: `vectordb-server` (Spring Boot 4.2.0; the parent POM imports its BOM, so JUnit is now Jupiter 6), ADR-0009 (HTTP API), Docker and compose, CI image job, load test. Core additions: `DurableCollection.openExisting`, numeric equality and `atLeast`/`atMost` in `Filters`, and keyword search on a pool of read-only connections (`KeywordReader`), which the load test showed was needed (lessons L24, L25). |
| 2026-12-08 | Release preparation for `v0.3.0`: `LICENSE` (MIT, copyright `techbyavanti`, chosen by the owner), `CHANGELOG.md`, and a configuration table in the README. CI on GitHub passed both jobs (build and tests on JDK 25; Docker image with health check). |
| 2026-12-08 | `v0.3.0` released (tag and GitHub release with the server JAR); version `0.4.0-SNAPSHOT`. Phase 4 added with four items chosen by the owner from the measured backlog: writes without a stall, faster keyword search, lower search latency, faster scans. |
| 2026-12-08 | `scripts/run.sh` (build, test, start, stop, status, logs, smoke, bench, data, embed; `--docker` for build, test, the service, and benchmarks), `docs/runbook.md`, and a short README, as the owner asked. The compose file reads `PORT`. |
| 2026-12-08 | Phase 5 (web UI in React) added as the owner asked, to start after Phase 4. |
| 2026-12-08 | Phase 4 item 1 done: background compaction (three phases, Lucene-style carried deletes, in-memory segment IDs, `Compaction.INLINE` for tests). SIFT-1M longest upsert wait 380.8 s inline against 0.55 s in the background. |
| 2026-12-08 | `scripts/run.sh` tested with and without Docker (service, smoke test with an API key, benchmark, full build and tests). The Linux run found a background-merge bug: a record written again during a merge was bound to its old row. Merge commits now move a record only from the exact copied row (`RecordMove`); regression test added (lesson L26). |
| 2026-12-08 | Phase 4 item 2 done: term pruning (schema version 3 with an `fts5vocab` table; counts cached per connection) and `ORDER BY rank`, which lets FTS5 sort before the join (lesson L27). FiQA keyword p50 2.98 times lower; nDCG@10 unchanged. |
| 2026-12-08 | Phase 4 item 3 done: background indexing of plain segments; default `minRows` 5,000 (was 20,000), chosen from a three-layout run. SIFT-1M `efSearch` 40: 1.86 to 0.71 ms at recall 0.961; FiQA-768: 12.9 times faster than exact at recall 0.977 (lesson L28). |
| 2026-12-08 | Phase 4 item 4 done, so Phase 4 is done: scan kernels (ADR-0010), Vector API through `--add-modules jdk.incubator.vector` in scripts, Docker, benchmarks, and tests; a round-robin scan report (`ScanKernelReport`), because machine load changed during a JMH run (lessons L29, L30). |
| 2026-12-08 | `v0.4.0` released (tag and GitHub release with the server JAR), as the owner asked; version `0.5.0-SNAPSHOT`. Next: Phase 5 (web UI). |
| 2026-12-08 | Phase 5 done: web UI (ADR-0011), `vectordb.ui-dir`, service settings in `/actuator/info`, `scripts/run.sh ui` and `ui-dev`, BEIR-to-JSON-Lines script, CI `ui` job; tested end to end in headless Chrome. |
| 2026-12-08 | Search check after Phase 5: SciFact (5,183) and NFCorpus (3,633) loaded through the UI; `scripts/eval/http_search_check.py` added; P@1 and recall@10 per mode in ADR-0011 (lessons L31, L32). |
| 2026-12-14 | `v0.5.0` released (tag and GitHub release with the server JAR and the web UI build), as the owner asked. |
| 2026-12-14 | Version `0.6.0-SNAPSHOT`. Phase 6 added with three items chosen by the owner: a scroll endpoint, a metadata index for filters, and a browser test of the UI in CI. |
| 2026-12-14 | Phase 6 item 1 done: scroll endpoint (ADR-0009) and record list in the UI (ADR-0011). |
| 2026-12-14 | Phase 6 item 2 done: metadata index for filters (ADR-0004 decision 7, ADR-0003 decision 7 rewritten), `indexedFields` in the API (ADR-0009) and the UI (ADR-0011), `MetadataIndexReport` (lesson L33). |
| 2026-12-16 | Documentation rewritten after the layout of `techbyavanti/recommendation-engine`, as the owner asked: new README, and `docs/ARCHITECTURE.md`, `DESIGN_DECISIONS.md`, `EVALUATION.md`, `ENGINEERING_PRACTICES.md`, `DATA.md`, `REFERENCES.md`, and `PROJECT_STATE.md`, which summarize the plan, the ADRs, and the reports. |
| 2026-12-16 | Phase 6 item 3 done: browser test of the web UI in CI (ADR-0012, lesson L34); `scripts/run.sh e2e`. Phase 6 done. |
| 2026-12-16 | Learning outcomes added to section 1, with evidence and open work; an IVF comparison and a report of when a vector database is not needed added to the backlog. |
| 2026-12-18 | `v0.6.0` released (tag and GitHub release with the server JAR and the web UI build), as the owner asked. |
| 2026-12-18 | Version `0.7.0-SNAPSHOT`. Phase 7 added with four items chosen by the owner: the `AUTO` open item of Phase 6, an IVF index against HNSW, product quantization, and the report of when a vector database is not needed. |
| 2026-12-18 | Phase 7 item 1 done: the `AUTO` gap of Phase 6 came from the benchmark loop, not from `AUTO` (lesson L35). `MetadataIndexReport` runs each filter in its own pass, and takes `--strategies`, `--percents`, `--interleave`, and `--keep`. ADR-0004 has the medians of three runs. |
| 2026-12-18 | Phase 7 item 2 done: IVF lists per segment (ADR-0004 decision 9, ADR-0001 decision 4), `IndexKind`, `IvfOptions`, `IvfReport`; measured against HNSW on SIFT-1M, GloVe-100, and FiQA-768 (lesson L36). |
| 2026-12-18 | Phase 7 item 3 done: product quantization (ADR-0005 decision 8, ADR-0001 decision 4), `CodeScan` for int8 and PQ, `QuantizationReport` with PQ and `--limit all` (lesson L37). |
| 2026-12-18 | Phase 7 item 4 done: `NoDatabaseReport`, `scripts/eval/index_libraries.py`, `BenchServer` (shared with `LoadTestReport`), `faiss-cpu` 1.16.1 (ADR-0013, lesson L38). Phase 7 done. |

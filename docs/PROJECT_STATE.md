# Project state

This document gives a new contributor the facts that they need before they change the system:

- what the project is and where it stands
- the rules that must not change
- the operational facts of the runtime and the dependencies, as tested
- the known limitations

It describes the system as it is now. [plan.md](plan.md) has the phases and the change log; git has the history.

## What this project is

A vector database in Java 25 with three parts:

- `vectordb-core`: a library that stores records (ID, vector, metadata, optional text) in durable collections and searches them with vector, keyword, and hybrid search.
- `vectordb-server`: a Spring Boot HTTP service over the library, with an API key, limits, and OpenAPI documentation.
- `vectordb-ui`: a React web UI that the service serves at `/ui/`.

## Status

| Item | State |
|---|---|
| Latest release | [v0.6.0](https://github.com/techbyavanti/vectordb-java/releases/tag/v0.6.0) (2026-12-18), with the server JAR and the web UI build |
| Development version | `0.7.0-SNAPSHOT` |
| Done | Phases 0 to 6: evaluation, storage engine, HNSW and hybrid search, service, performance, web UI, record browsing, metadata index, browser test in CI |
| Done in development | Phase 7: the `AUTO` filter item, IVF lists beside HNSW, product quantization, and the report of when a vector database is not needed. Not released yet. |
| Backlog | Learned embedding models, fewer dimensions, a larger `M` for GloVe-like data, post-filtering with a graph fallback, replication |

## Rules that must not change

### Data safety

1. **The log comes first.** A write is acknowledged only after its log frame is forced (durability per request) or appended (durability per interval). The records table is never ahead of the forced log.
2. **The manifest is the single commit point.** A flush or a merge writes its file, forces the directory, and then commits the manifest in one SQLite transaction. A file that the manifest does not list is deleted at recovery.
3. **Segment files never change.** A delete is a new deleted-rows generation in a separate file.
4. **Each crash point has a crash test.** A new step between two durable writes needs a new crash point and a test.

### Architecture

1. The core library imports only JDK packages, JSpecify, and `java.sql`. Its one runtime dependency is the SQLite JDBC driver. ArchUnit checks this.
2. `dev.vectordb.index` depends only on the JDK and sees vectors through a scorer interface.
3. Only `PanamaKernels` uses `jdk.incubator.vector`, and the core works without the module.
4. In the service, controllers use DTOs only; they do not use core types. Errors are RFC 9457 Problem Details with a stable `code`.
5. One writer at a time for each collection. Searches run on snapshots without the writer lock.

### Process

1. A new variant (metric, filter strategy, filter operator, search mode, schema version) is a new type or enum constant, not a new branch in a `switch`.
2. Each performance claim has a report with its baseline measured in the same run.
3. A new dependency or a changed decision updates its ADR and the plan in the same change.

## Operational facts

| Fact | Detail |
|---|---|
| JVM flags | `--enable-native-access=ALL-UNNAMED` (the SQLite driver loads a native library) and `--add-modules jdk.incubator.vector` (the fast scan loops). `scripts/run.sh` and the Docker image set both. Without the second flag, the JVM logs one message and runs scalar loops. |
| macOS durability | SQLite uses a plain `fsync` unless `PRAGMA fullfsync=ON`. The project sets it, and full sync, at commit points only. A test checks the pragmas after each kind of commit. |
| Collection directory | `collection.db` (settings, records, manifest, FTS5 index), `seg_<id>.seg`, `seg_<id>.del_<gen>`, and `wal_<first sequence>.log` |
| Schema | Records database schema version 3, migrated when a collection opens. Segment format version 1; the optional IVF and PQ sections (header fields 104 and 112) are 0 in older files, so they open unchanged. |
| Fixed at creation | Dimension, metric, storage (float32 or int8), and indexed fields. A change needs a rebuild of the collection. |
| Service settings | `VECTORDB_DATA_DIR` (default `./data/collections`), `VECTORDB_API_KEY` (empty: no authentication, with a warning), `VECTORDB_UI_DIR` (empty: no web UI). Limits: 32 MiB body, 1,000 records per batch, `k` up to 1,000. |
| Ports and endpoints | `8080`. API at `/v1`, health at `/actuator/health/liveness` and `/readiness`, settings at `/actuator/info`, OpenAPI at `/v3/api-docs` and `/swagger-ui.html`, web UI at `/ui/`. |
| Build tools | JDK 25 and Maven 3.9 for Java; Node.js 24 to build the web UI and run the browser test (Playwright downloads Chromium); a Python virtual environment (`scripts/setup-python.sh`) for the data scripts. |
| Metadata index | Built in memory for each segment, in advance at open and after each merge, outside the writer lock. 1.27 to 2.80 s for 1,000,000 rows with one indexed field. |

## Known limitations

- One process owns a data directory. There is no replication or sharding.
- The service does not embed text. Vector search needs a vector from the client, or a stored record ("more like this" in the UI).
- GloVe-100 needs `efSearch` 320 for recall@10 0.96. A larger `M` is not measured yet.
- Int8 search without rerank has 1.6 to 2.3 points lower recall@10 than with a float query.
- The metadata index is rebuilt at each open, and indexed fields cannot change after creation.
- Without the metadata index, the 3% limit of `AUTO` for a sampled filter is low for SIFT-1M: at 5%, the exact scan is faster than the graph.
- The browser test runs only in Chromium, with 25 small records. It checks that the pages work, not search quality or speed.
- Performance numbers come from one development machine. CI checks correctness, not latency.

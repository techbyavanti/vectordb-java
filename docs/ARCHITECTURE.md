# Architecture: a tour for reviewers

This document helps you read the code in a useful order. You do not need to read each file.

- For the reasons behind the main decisions, see [DESIGN_DECISIONS.md](DESIGN_DECISIONS.md).
- For the rules that must not change and the known limitations, see [PROJECT_STATE.md](PROJECT_STATE.md).

## Modules

| Module | Depends on | Purpose |
|---|---|---|
| `vectordb-core` | JDK, SQLite JDBC driver | The database library |
| `vectordb-eval` | JDK, Jackson | Data set loaders and ranking metrics |
| `vectordb-bench` | `vectordb-core`, `vectordb-eval`, JMH | Benchmarks and report programs |
| `vectordb-server` | `vectordb-core`, Spring Boot | The HTTP service |
| `vectordb-ui` | React (npm, not Maven) | The web UI, served by `vectordb-server` at `/ui/` |

## Recommended reading order

1. **The public API of the core: `dev.vectordb`.** Start with `VectorRecord`, `Metric`, `Filters`, `CollectionOptions`, and `Hit`. Then read the Javadoc of `DurableCollection`: it states the write path, the recovery steps, the directory layout, and the concurrency rules in one place.
2. **The write path.** In `DurableCollection`, follow `upsert` → `write` → `drain` → `flush`. The classes it uses are in `dev.vectordb.storage`:
   - `WalWriter`, `WalReader`, `WalFormat`, `WalBatchCodec`: the write-ahead log, with CRC32C frames and group commit.
   - `RecordStore` and `SchemaMigrations`: the SQLite records table, the manifest, and the FTS5 keyword index.
   - `SegmentWriter` and `Segment`: the immutable segment file (float32 vectors, int8 or PQ codes, metadata, and an HNSW graph or IVF lists), read through memory mapping.
   - `DeletedRows` and `Manifest`: tombstone generations and the single commit point.
3. **Recovery.** `DurableCollection.recover` reads the manifest, deletes files that it does not list, replays the log, and rebuilds the pending tombstones. `DurableCollection.FaultInjector` and `DurableCollection.CrashPoint` name the 6 points where the crash tests stop the process.
4. **Compaction.** `CompactionPolicy` selects segments by size tier. `Merge` copies the live rows and builds the new index (a graph, or IVF lists with the rows in list order) without the writer lock; `commitMerge` carries the deletes made during the merge into the new segment.
5. **The read path.** A search takes a `Snapshot` (the memtable and a list of `SegmentView`s, each with a reference-counted `SegmentRef`). `SegmentSearch` searches each segment:
   - `dev.vectordb.index`: `HnswBuilder`, `HnswSearcher`, and `OnHeapHnswGraph`. This package sees vectors only through a scorer interface, so it does not depend on the storage layer.
   - `FilterStrategy` and one `GraphFilter` class for each strategy: `AUTO`, `EXACT`, `IN_GRAPH`, `POST_FILTER`.
   - `SegmentFilter`, `MetadataIndex`, and `FieldIndex`: the metadata index. A filter from `Filters` answers from it with a bit set of rows.
   - `dev.vectordb.vectorization`: `VectorKernels` with `ScalarKernels` and `PanamaKernels`. `KernelLoader` loads the Vector API version by reflection when the JVM has the incubator module.
6. **Keyword and hybrid search.** `KeywordReader` and `KeywordQuery` run BM25 on a pool of read-only SQLite connections. `Rrf` fuses the two lists.
7. **The service: `vectordb-server`.** The layers are controller (`api`, HTTP and DTOs only) → service (`service`) → `vectordb-core`. Start at `CollectionRegistry`, which opens one `DurableCollection` for each directory. `FilterTranslator` maps the JSON filter syntax to `Filters`. `ApiExceptionHandler` maps each error to RFC 9457 Problem Details with a stable `code`.
8. **The web UI: `vectordb-ui/src`.** `App.tsx` holds the page table and the hash routing. `api/client.ts` is the only code that calls the service. The logic in `lib/` (JSON Lines parser, console parser, paging) has unit tests.

## Rules that the build checks

ArchUnit tests fail the build when a rule breaks:

| Rule | Test |
|---|---|
| The core imports only JDK packages, JSpecify, and `java.sql`. | `vectordb-core` `ArchitectureTest.coreDependsOnlyOnJdk` |
| Only `PanamaKernels` uses `jdk.incubator.vector`. | `ArchitectureTest.onlyPanamaKernelsUseTheIncubatorModule` |
| `dev.vectordb.index` depends only on the JDK. | `ArchitectureTest.indexDependsOnlyOnJdk` |
| Controllers do not use core types, and DTOs depend on nothing in the service. | `vectordb-server` `ArchitectureTest` |

## Concurrency model

- **One writer.** Writes, flushes, merge commits, `get`, `size`, and `scroll` hold the writer lock. Only the writer uses the SQLite connection of the collection.
- **Many readers.** A search takes a short read lock to get the current snapshot and then runs without locks. A segment file stays mapped until the last snapshot that uses it releases it.
- **Background merges.** A merge plans and commits under the writer lock and runs the copy and the graph build without it. Writes continue during the build.
- **Keyword search** uses its own pool of read-only connections, so it does not wait for the writer.

## What each type of test covers

| Test type | What it uses | Example |
|---|---|---|
| Unit tests of formats and structures | Files in a temporary directory | `WalTest`, `SegmentTest`, `ManifestTest`, `HnswTest` |
| Collection tests against brute force | An in-memory exact collection as the oracle | `DurableCollectionTest`, `DurableCollectionIndexTest`, `DurableCollectionScrollTest` |
| Crash tests | A `FaultInjector` that throws at a named crash point, then a reopen | `DurableCollectionTest` |
| Concurrency tests | Reader threads during writes, flushes, and merges | `DurableCollectionConcurrencyTest`, `BackgroundCompactionTest` |
| Property-style tests | Random data with a fixed seed, checked against a second computation | `MetadataIndexTest`, `VectorKernelsTest`, `Int8QuantizationTest` |
| HTTP tests | `@SpringBootTest` with MockMvc on a real data directory | `ApiEndToEndTest`, `SecurityTest`, `WebUiTest` |
| Metric tests | Hand-computed values; a cross-check against `pytrec_eval` | `MetricsTest`, `benchmarks/reports/metrics-crosscheck.md` |
| UI tests | Vitest on the parsing, batching, and paging logic | `vectordb-ui/src/lib/*.test.ts` |
| Browser tests | Playwright in Chromium against a new service with an API key: the UI flow and a phone-width check; a CDP session fails the test on any failed request or browser error | `vectordb-ui/e2e/ui-flow.spec.ts`, `vectordb-ui/e2e/phone.spec.ts` (ADR-0012) |

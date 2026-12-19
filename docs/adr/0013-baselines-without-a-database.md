# ADR-0013: Baselines without a database (NumPy and FAISS) for the report of when a vector database is not needed

Status: Accepted
Date: 2026-12-18

## Context

Plan Phase 7 item 4 and the learning outcome "know when you do not need a vector database". Earlier reports compare this project only with itself: exact search against HNSW, float32 against int8. A user who has 10,000 or 100,000 vectors must also know what a brute-force scan in memory or an index library gives, and what the database adds for its cost. The acceptance: one report with latency (p50, p95), recall@10, load or build time, and memory for each option and size, measured in one run on one machine, and a table of the features that each option gives.

The report needs an index library. Index libraries are written in C++ and used from Python, so the report needs a new Python dependency. The plan requires a comparison first.

## Open-source designs compared

Sources read on PyPI (`https://pypi.org/pypi/<name>/json`) on 2026-12-18:

| Library | Latest version and date | Dependencies | License | Wheels for macOS arm64 and Python 3.12 | Indexes |
|---|---|---|---|---|---|
| FAISS (`faiss-cpu`) | 1.16.1, 2026-12-04 | `numpy>=1.25`, `packaging` | MIT | Yes (`cp310-abi3`, macOS 15) | Exact (`IndexFlat`), HNSW, IVF, PQ, and more |
| hnswlib | 0.8.0, 2023-12-03 | `numpy` | Not stated in the metadata | No: source only, needs a C++ compiler | HNSW only |
| USearch | 2.26.6, 2026-10-25 | `numpy`, `tqdm`, `numkong>=7.8.6` | Apache-2.0 | Yes | HNSW only |

## Decision

1. **Library:** `faiss-cpu==1.16.1`, pinned in `scripts/requirements.txt` (Python tools, not the Java build). One library gives an exact index and an HNSW index with the same `M` and `efConstruction` as this project, and it has wheels for the development machine and for Linux. hnswlib would need a compiler; USearch has two more dependencies and only HNSW.
2. **Options measured** for the first N rows of one dataset, at N = 10,000, 100,000, and 1,000,000 (SIFT, 128 dimensions):
   - NumPy brute force: one float32 matrix-vector product and `argpartition` per query.
   - FAISS `IndexFlatL2` (exact) and `IndexHNSWFlat` (`M` 16, `efConstruction` 100; `efSearch` 40 and 100).
   - The in-memory Java array of Phase 0 (`VectorCollection`, exact).
   - The core library (`DurableCollection`): exact, and HNSW with `efSearch` 40 and 100.
   - The HTTP service on the collection that the core library wrote (HNSW, `efSearch` 100, the service default).
3. **One run, one thread.** `NoDatabaseReport` (Java) runs `scripts/eval/index_libraries.py` as a child process for each size, measures the Java options in its own process, and starts the server JAR as a child process (`BenchServer`, shared with `LoadTestReport`). Every option answers one query at a time on one thread: the script sets the BLAS and OpenMP threads to 1 before NumPy and FAISS load.
4. **The same quality rule for all options:** recall@10 with the ann-benchmarks tie rule, against a double-precision brute force over the same rows (computed in Java for the Java options, and in NumPy for the Python options).
5. **Memory:** the vectors and the index in memory for NumPy, FAISS (`serialize_index` size), and the Java array; the collection files for the core library and the service; and the resident memory of the server process after the queries.
6. **Features** are listed from the code and the ADRs, not measured.

## Measured result

`benchmarks/reports/no-vectordb.md` (2026-12-18, `NoDatabaseReport`; FAISS 1.16.1, NumPy 2.2.1). SIFT, first N rows, 1,000 queries after 200 warm-up queries, one thread, warm memory.

| Rows | Option | recall@10 | p50 | p95 | Load or build | Data and index |
|---|---|---|---|---|---|---|
| 10,000 | NumPy exact | 1.0000 | 0.15 ms | 0.20 ms | 0.001 s | 5.2 MB |
| 10,000 | FAISS flat (exact) | 1.0000 | 0.12 ms | 0.13 ms | 0.007 s | 5.1 MB |
| 10,000 | FAISS HNSW, `efSearch` 100 | 0.9993 | 0.07 ms | 0.07 ms | 0.56 s | 6.6 MB |
| 10,000 | Java array exact | 1.0000 | 0.36 ms | 0.46 ms | 0.08 s | 5.1 MB |
| 10,000 | Core library exact | 1.0000 | 0.34 ms | 0.35 ms | 1.6 s | 7.5 MB |
| 10,000 | Core library HNSW, `efSearch` 100 | 0.9947 | 0.09 ms | 0.10 ms | 1.6 s | 7.5 MB |
| 10,000 | HTTP service | 0.9947 | 1.01 ms | 1.57 ms | 2.7 s (start) | 7.5 MB; process 468 MB |
| 100,000 | NumPy exact | 1.0000 | 2.17 ms | 3.90 ms | 0.02 s | 51.6 MB |
| 100,000 | FAISS flat (exact) | 1.0000 | 1.25 ms | 1.49 ms | 0.004 s | 51.2 MB |
| 100,000 | FAISS HNSW, `efSearch` 100 | 0.9940 | 0.17 ms | 0.23 ms | 11.6 s | 65.6 MB |
| 100,000 | Java array exact | 1.0000 | 3.57 ms | 4.31 ms | 0.11 s | 51.2 MB |
| 100,000 | Core library exact | 1.0000 | 3.74 ms | 6.02 ms | 14.6 s | 74.9 MB |
| 100,000 | Core library HNSW, `efSearch` 100 | 0.9977 | 0.46 ms | 0.76 ms | 14.6 s | 74.9 MB |
| 100,000 | HTTP service | 0.9977 | 1.76 ms | 3.04 ms | 3.7 s (start) | 74.9 MB; process 502 MB |
| 1,000,000 | NumPy exact | 1.0000 | 16.76 ms | 24.07 ms | 1.0 s | 516 MB |
| 1,000,000 | FAISS flat (exact) | 1.0000 | 12.55 ms | 21.59 ms | 0.6 s | 512 MB |
| 1,000,000 | FAISS HNSW, `efSearch` 40 | 0.9095 | 0.10 ms | 0.16 ms | 275 s | 656 MB |
| 1,000,000 | FAISS HNSW, `efSearch` 100 | 0.9742 | 0.22 ms | 0.31 ms | 275 s | 656 MB |
| 1,000,000 | Java array exact | 1.0000 | 37.05 ms | 43.84 ms | 4.0 s | 512 MB |
| 1,000,000 | Core library exact | 1.0000 | 33.03 ms | 43.34 ms | 382 s | 754 MB |
| 1,000,000 | Core library HNSW, `efSearch` 40 | 0.9618 | 1.32 ms | 1.73 ms | 382 s | 754 MB |
| 1,000,000 | Core library HNSW, `efSearch` 100 | 0.9912 | 2.55 ms | 3.85 ms | 382 s | 754 MB |
| 1,000,000 | HTTP service | 0.9912 | 2.53 ms | 3.59 ms | 3.7 s (start) | 754 MB; process 1,010 MB |

- Up to 100,000 rows, an exact scan takes 0.12 to 3.74 ms in every option, at recall 1.0 and with no index to build. An index or a database is not needed for speed at this size.
- At 1,000,000 rows, an exact scan takes 12.6 to 37.1 ms. An index is needed for a latency below about 3 ms.
- Exact search in FAISS (BLAS) is 2.6 to 3.0 times faster than the Java scan of this project at 100,000 and 1,000,000 rows (1.25 against 3.74 ms; 12.55 against 33.03 ms), and NumPy is 1.7 to 2.0 times faster.
- At 1,000,000 rows, FAISS HNSW with one graph is 12 to 14 times faster than the core library with 9 graphs (one per segment, ADR-0004), at lower recall (0.22 ms at 0.974 against 2.55 ms at 0.991; 0.10 ms at 0.910 against 1.32 ms at 0.962). A search of 9 graphs reads 9 beams of `efSearch`; one graph reads one.
- The HTTP service adds about 0.9 to 1.3 ms per query to the core library at 10,000 and 100,000 rows (JSON and the HTTP round trip). At 1,000,000 rows, its p50 was the same as the core library's in this run (2.53 against 2.55 ms). The server process used 468 to 1,010 MB of resident memory.
- Build: the FAISS graph of 1,000,000 rows took 275 s on one thread; the durable write with all merges and graphs took 382 s. A NumPy array or a FAISS flat index is ready in about 1 s.

Features, from the code and the ADRs (not measured):

| Option | Writes survive a crash | Update and delete one record | Metadata filters | Keyword and hybrid search | Other processes can search | Index build |
|---|---|---|---|---|---|---|
| NumPy array | No | The caller changes the array | The caller's code | No | No | None |
| FAISS index | No (the caller saves and loads the index file) | Not measured | Not measured | No | No | In the caller's process |
| Java array (`VectorCollection`) | No | Yes | Yes (predicates) | No | No | None |
| Core library (`DurableCollection`) | Yes (WAL, ADR-0001) | Yes | Yes, with an index (ADR-0004) | Yes (ADR-0006) | No (one process) | Background merges |
| HTTP service | Yes | Yes | Yes | Yes | Yes, with an API key (ADR-0009) | Background merges |

Guide that follows from the measurements:

- Fewer than about 100,000 vectors that change rarely: a NumPy array or a FAISS flat index in the process is enough. Exact search takes 1 to 2 ms, and recall is 1.0.
- About 1,000,000 vectors, read-only, one process: a FAISS HNSW index gives about 0.1 to 0.2 ms at recall 0.91 to 0.97, if the build time (275 s here) and the rebuild after changes are acceptable.
- Records that change, must survive a crash, need filters or keyword search, or are shared by other processes: a database. Here it costs 2 to 3 times more per exact search than FAISS, and per-segment graphs cost 12 to 14 times more per approximate search than one FAISS graph, at higher recall.

## Consequences

- The report shows the cost of each feature of the database (durability, filters, keyword search, the API) against a library that has none of them.
- The Python environment gets one more package; `scripts/setup-python.sh` installs it.
- The report measures latency for one client. Throughput with many clients is in the load test (`load-test.md`).

## Alternatives considered

- **hnswlib.** The library that the HNSW of this project follows (ADR-0004). No wheel for Python 3.12 on macOS arm64, and no release since 2023. Rejected.
- **USearch.** Wheels exist, but it has two more dependencies and only an HNSW index. Rejected.
- **A Java index library (JVector, Lucene).** It would run in the same JVM, but it would compare Java with Java; the question of the report is whether a library outside a database is enough. Rejected for this report.
- **Each option in its own run.** Simpler scripts, but machine load changes between runs (lesson L20). Rejected.

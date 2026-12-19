# vectordb-java

[![CI](https://github.com/techbyavanti/vectordb-java/actions/workflows/ci.yml/badge.svg)](https://github.com/techbyavanti/vectordb-java/actions/workflows/ci.yml)

A vector database in Java 25, built from an in-memory prototype to a released HTTP service.
It stores embeddings with metadata and text, survives a crash, and searches with an HNSW index, metadata filters, BM25 keyword search, and hybrid search.

Latest release: [v0.6.0](https://github.com/techbyavanti/vectordb-java/releases/tag/v0.6.0) ([changes](CHANGELOG.md)).

## Summary

| | |
|---|---|
| **What it is** | A database library (`vectordb-core`), an HTTP service (Spring Boot), and a React web UI. The core library uses only JDK packages and the SQLite JDBC driver. |
| **Data** | Public benchmark sets: SIFT-1M and GloVe-100 for speed and recall; BEIR SciFact, NFCorpus, and FiQA, with human relevance judgments, for search quality. |
| **Scope** | Durable storage with crash recovery, HNSW per segment, int8 quantization, filtered search with a metadata index, BM25, weighted Reciprocal Rank Fusion, an HTTP API, and a web UI. |
| **Engineering** | 13 Architecture Decision Records, 38 lessons in STARR format, 241 Java tests, 20 UI unit tests, and 2 browser tests, zero-warning build with Error Prone, NullAway, and ArchUnit, and CI on JDK 25 that runs the browser test against the Docker image. |
| **Run it** | `scripts/run.sh start --docker` on a laptop. |

## Where to start

| You are a... | Read this | Time |
|---|---|---|
| Recruiter | [Summary](#summary), [What this project shows](#what-this-project-shows), and [Results](#results) | 2 minutes |
| Hiring manager | [What this project shows](#what-this-project-shows), [Results](#results), then [docs/EVALUATION.md](docs/EVALUATION.md) | 10 minutes |
| Engineering manager | [docs/ENGINEERING_PRACTICES.md](docs/ENGINEERING_PRACTICES.md), [docs/DESIGN_DECISIONS.md](docs/DESIGN_DECISIONS.md), and [docs/lessons-learned.md](docs/lessons-learned.md) | 15 minutes |
| Code reviewer | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), which gives a reading order through the code | 30 minutes |

## What this project shows

- **Storage engine design.** A write-ahead log, a SQLite records table and manifest, immutable memory-mapped segments, tombstones, and tiered compaction in the background. Tests stop the process at 6 named crash points and check the data after recovery. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [ADR-0001](docs/adr/0001-persistence-design.md).
- **Search internals.** An HNSW graph or IVF lists in each segment file, a filter planner that selects an exact scan or the graph from the selectivity of the filter, and an in-memory metadata index per segment. See [ADR-0004](docs/adr/0004-approximate-index.md).
- **Relevance measurement.** Ranking metrics checked against `pytrec_eval`, and BM25 and hybrid search measured on three BEIR data sets. The standard fusion setting lost to vector search; the measured default wins on all three sets. See [docs/EVALUATION.md](docs/EVALUATION.md).
- **Performance work with evidence.** Each change is measured against its baseline in the same run: background compaction, keyword query plans, scan kernels with the Vector API, and the metadata index. See [benchmarks/reports/](benchmarks/reports/).
- **Retrieval trade-offs, measured.** What the core data structures save, how much smaller embeddings cost in recall (int8, and product quantization, which reads 16 times fewer bytes but was not faster when the data is in memory), and how fast an exact scan is without any index. How a graph (HNSW) and clusters (IVF) compare on three data sets: HNSW is faster on SIFT, IVF on GloVe, and the IVF index is 4 to 149 times smaller. Against NumPy and FAISS on the same rows: up to 100,000 vectors, an exact scan in memory takes at most a few milliseconds, so no database is needed for speed; FAISS is 2.6 to 3.0 times faster at exact search, and the database adds durability, updates, filters, keyword search, and an API. See [Results by learning outcome](docs/EVALUATION.md#results-by-learning-outcome).
- **Research-based design.** Each feature starts with a comparison of mature systems, such as Lucene, hnswlib, Qdrant, Weaviate, Chroma, RocksDB, and SQLite, recorded in an ADR. See [docs/DESIGN_DECISIONS.md](docs/DESIGN_DECISIONS.md) and [docs/REFERENCES.md](docs/REFERENCES.md).

## How it works

```mermaid
flowchart LR
    client[Client or web UI] -- HTTP /v1 --> api[vectordb-server]
    api --> core[DurableCollection]
    core -- 1. append and force --> wal[(Write-ahead log)]
    core -- 2. apply --> db[(SQLite: records, manifest, FTS5)]
    core -- 2. apply --> mem[Memtable]
    mem -- flush --> seg[(Segments: vectors, int8 codes, HNSW graph)]
    seg -- background merge --> seg
    core -- search on a snapshot --> mem
    core -- search on a snapshot --> seg
```

1. A write is appended to the write-ahead log. The service acknowledges it after the log is forced to disk.
2. The write goes to the SQLite records table and to the in-memory table (memtable).
3. A full memtable becomes an immutable segment file. A background merge joins segments and builds an HNSW graph for each large segment.
4. A search takes a snapshot of the memtable and the segments, so it runs during writes, flushes, and merges.
5. Vector search uses the graph or an exact scan. Keyword search uses SQLite FTS5 with BM25. Hybrid search merges the two lists with weighted Reciprocal Rank Fusion.

## Search modes

| Mode | What it does |
|---|---|
| **Vector** | Finds the nearest embeddings with HNSW (large segments) or an exact scan (small segments and the memtable). Metrics: cosine, dot product, L2. Storage: float32, or int8 with float32 rerank. |
| **Keyword** | Ranks the records with text by BM25 (SQLite FTS5). Terms that are in at least half of the records are left out. |
| **Hybrid** | Merges the vector list and the keyword list with weighted RRF (k = 10, keyword weight 0.4, measured on BEIR). |
| **Filter** | A metadata filter in the Chroma style (`$eq`, `$in`, `$gt`, `$gte`, `$lt`, `$lte`, `$and`, `$or`) applies to all three modes. Indexed fields use the metadata index. |
| **Scroll** | Pages through the records in ID order, with an optional filter. |

## Results

All numbers come from [benchmarks/reports/](benchmarks/reports/), with the baseline measured in the same run.

| Topic | Before | After | Data |
|---|---|---|---|
| HNSW search, recall@10 0.961 | Exact scan | 18.5 times faster | SIFT-1M |
| Exact search, 100,000 rows, no database | Core library 3.74 ms | FAISS flat 1.25 ms, NumPy 2.17 ms | SIFT |
| IVF against HNSW, same recall (0.96 to 0.97) | HNSW 9.03 ms, 156 MB graph | IVF 5.78 ms, 1.05 MB lists | GloVe-100 |
| Filtered search, 1% of rows match | 32.98 ms (no index) | 0.51 ms (metadata index), same recall | SIFT-1M |
| Hybrid search nDCG@10 | Vector 0.407 (equal-weight RRF: 0.354) | 0.408 | BEIR FiQA |
| Keyword search p50 | 49.4 ms | 16.6 ms, same nDCG@10 | BEIR FiQA |
| Keyword search under load | 7 queries/s | 51 queries/s | FiQA over HTTP |
| Longest write wait during a load | 380.8 s (merge under the writer lock) | 0.55 s (background merge) | SIFT-1M |
| Int8 scan, 768 dimensions | 71.8 ms (v0.3.0 loop) | 11.5 ms (Vector API) | 100,000 random rows |

[docs/EVALUATION.md](docs/EVALUATION.md) explains the method and how to read the numbers, including the negative results.

## Technology

| Area | Technology |
|---|---|
| Core library | Java 25, JDK only (memory-mapped files, `FileChannel`, Vector API incubator module), SQLite through `sqlite-jdbc` |
| Service | Spring Boot 4.2, Spring Security (API key), Actuator, springdoc-openapi |
| Web UI | React 19, TypeScript 7, Vite 8, Vitest |
| Evaluation | Java metrics checked against `pytrec_eval`; Python scripts for data and embeddings (`fastembed`, BGE-base) |
| Benchmarks | JMH, and report programs that write Markdown and JSON |
| Build and quality | Maven, Spotless (google-java-format), Error Prone, NullAway with JSpecify, ArchUnit, Maven Enforcer, JaCoCo |
| Run and CI | Docker, Docker Compose, GitHub Actions |

## Run it

You need Docker, or JDK 25 and Maven 3.9 (and Node.js 24 for the web UI).

```bash
scripts/run.sh start --docker     # 1. Start the service at http://localhost:8080 (web UI at /ui/).
scripts/run.sh smoke              # 2. Create a collection, write records, and search.
scripts/run.sh stop --docker      # 3. Stop the service.
scripts/run.sh e2e --docker       # Browser test of the web UI against the image, as in CI.
```

A search over HTTP:

```bash
curl -X PUT localhost:8080/v1/collections/docs -H 'Content-Type: application/json' \
     -d '{"dim": 3, "metric": "cosine", "indexedFields": ["year"]}'
curl -X PUT localhost:8080/v1/collections/docs/records -H 'Content-Type: application/json' \
     -d '{"records": [{"id": "a", "vector": [1, 0, 0], "metadata": {"year": 2024}, "text": "red apple"}]}'
curl localhost:8080/v1/collections/docs/search -H 'Content-Type: application/json' \
     -d '{"mode": "hybrid", "vector": [1, 0, 0], "text": "apple", "k": 5, "filter": {"year": {"$gte": 2020}}}'
```

API documentation: `http://localhost:8080/swagger-ui.html`. [docs/runbook.md](docs/runbook.md) gives each task in detail: build, test, data sets, benchmarks, backup, and problems.

## Repository map

| Folder | Contents |
|---|---|
| [`vectordb-core/`](vectordb-core) | The database library: collections, storage, HNSW index, scan kernels |
| [`vectordb-server/`](vectordb-server) | The HTTP service (Spring Boot) |
| [`vectordb-ui/`](vectordb-ui) | The web UI (React, TypeScript) |
| [`vectordb-eval/`](vectordb-eval) | Data set loaders and ranking metrics |
| [`vectordb-bench/`](vectordb-bench) | JMH benchmarks and report programs |
| [`benchmarks/reports/`](benchmarks/reports) | The measured reports, in Markdown and JSON |
| [`scripts/`](scripts) | `run.sh` for all tasks, data set and embedding scripts, evaluation checks |
| [`docs/`](docs) | Project documentation, the plan, and the ADRs |

## Documentation

| Document | Contents |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | A tour of the code for reviewers: reading order, layers, and tests |
| [docs/DESIGN_DECISIONS.md](docs/DESIGN_DECISIONS.md) | The main technical decisions, the alternatives, and the trade-offs, with links to the ADRs |
| [docs/EVALUATION.md](docs/EVALUATION.md) | The measurement method, a summary of the results, and the results by learning outcome |
| [docs/ENGINEERING_PRACTICES.md](docs/ENGINEERING_PRACTICES.md) | Tests, CI, static analysis, and code standards |
| [docs/DATA.md](docs/DATA.md) | The data sets, their sizes, and their limits |
| [docs/REFERENCES.md](docs/REFERENCES.md) | The papers and open-source systems behind each design |
| [docs/PROJECT_STATE.md](docs/PROJECT_STATE.md) | Rules that must not change, operational facts, and known limitations |
| [docs/plan.md](docs/plan.md) | Phases, status, backlog, and the change log of the plan |
| [docs/adr/](docs/adr) | One Architecture Decision Record for each decision, with its measurements |
| [docs/lessons-learned.md](docs/lessons-learned.md) | 38 lessons in STARR format |
| [docs/runbook.md](docs/runbook.md) | Step-by-step instructions for each task |
| [docs/engineering-standards.md](docs/engineering-standards.md) | The full code rules |

## Limitations

- One process owns a data directory. There is no replication or sharding.
- The service does not embed text. Vector search needs a vector from the client.
- The fast scan loops need `--add-modules jdk.incubator.vector`; without it, scalar loops run.
- The metadata index is in memory: each open builds it again (1.27 to 2.80 s for 1,000,000 rows with one indexed field).
- Performance numbers come from one development machine. CI checks correctness, not latency.

For the full list, see [docs/PROJECT_STATE.md](docs/PROJECT_STATE.md).

## License

MIT. See [LICENSE](LICENSE).

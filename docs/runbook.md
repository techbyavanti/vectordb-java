# Runbook

How to build, run, check, and measure vectordb. Every task uses `scripts/run.sh`. Add `--docker` to run a task in Docker instead of on the local machine.

## 1. Requirements

| Task | Without Docker | With Docker |
|---|---|---|
| Build, test, service | JDK 25 or later, Maven 3.9 or later | Docker with Compose v2 |
| Web UI | Node.js 24 or later with npm (without it, the service runs without the UI) | Included in the image |
| Datasets and embeddings | [uv](https://github.com/astral-sh/uv) (it installs Python 3.12) | Not available: run them locally |
| Benchmarks | JDK 25 and up to 12 GB of memory | Docker with up to 12 GB of memory |

With Docker, Maven keeps its downloads in the Docker volume `vectordb-m2`.

## 2. Build and test

```bash
scripts/run.sh build              # compile, all tests, Error Prone, NullAway, ArchUnit, format check
scripts/run.sh test               # the same, plus the JDK-only checks (scripts/test.sh)
scripts/run.sh package            # only the JARs, no tests
scripts/run.sh build --docker     # the same build in a Maven container
```

The build must end with `BUILD SUCCESS` and no `[WARNING]` lines. To fix the format, run `mvn spotless:apply`.

## 3. Run the service

```bash
scripts/run.sh start              # local: java -jar ..., log in target/server.log
scripts/run.sh start --docker     # Docker: docker compose up, waits for the health check
scripts/run.sh status [--docker]  # "ready" when the service accepts requests
scripts/run.sh smoke              # create, write, search, and delete a test collection
scripts/run.sh logs [--docker]    # follow the log
scripts/run.sh stop [--docker]    # graceful stop: every collection is flushed first
```

Settings (environment variables):

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8080 | HTTP port |
| `VECTORDB_API_KEY` | empty | When set, `/v1/**` needs the header `X-API-Key` with this value |
| `VECTORDB_DATA_DIR` | `./data/collections` | Data directory without Docker. In Docker, the data is in the volume `vectordb-data` |
| `VECTORDB_DURABILITY` | `REQUEST` | `INTERVAL` forces the write-ahead log every 200 ms instead of on each write (ADR-0001) |
| `VECTORDB_LIMITS_MAX_REQUEST_BYTES` | 33554432 | Largest request body (32 MiB) |
| `VECTORDB_LIMITS_MAX_BATCH` | 1000 | Most records per upsert and IDs per delete |
| `VECTORDB_LIMITS_MAX_K` | 1000 | Largest `k` of a search |
| `VECTORDB_UI_DIR` | empty (`scripts/run.sh` sets `vectordb-ui/dist`) | Folder of the built web UI, served at `/ui/` (ADR-0011). Empty: no UI |

All settings, with their defaults, are in `vectordb-server/src/main/resources/application.yml`. The API is in `docs/adr/0009-http-api.md`; the running service serves it at `/swagger-ui.html`.

## 4. Web UI

Open `http://localhost:8080/ui/`. When the service has an API key, type it at the top right; the UI keeps it until the tab closes.

```bash
scripts/run.sh ui                 # build the UI into vectordb-ui/dist (start does this when npm is present)
scripts/run.sh ui-dev             # live reload on http://localhost:5173/ui/ against a running service
cd vectordb-ui && npm test        # unit tests
scripts/run.sh e2e                # browser test against the JAR (ADR-0012)
scripts/run.sh e2e --docker       # browser test against the Docker image, as CI runs it
```

The browser test starts its own service on port 18080 (`E2E_PORT`) with a new API key and an empty data folder, and stops it at the end. The first run downloads Chromium for Playwright. Without `--docker` it builds the JAR and the UI first. On a failure, `cd vectordb-ui && npx playwright show-report` opens the report; the trace and the screenshot are in `vectordb-ui/test-results/`.

To try search on real data, load BEIR SciFact through the Load page:

1. `scripts/run.sh data scifact` and `scripts/run.sh embed scifact` (once; the embeddings take some minutes).
2. `python3 -I scripts/datasets/beir_to_jsonl.py scifact`: writes `data/beir/scifact/scifact-records.jsonl` (5,183 records) and `scifact-queries.jsonl` (queries with vectors, to paste into vector search).
3. In the UI: create a collection `scifact` with dim 768 and metric cosine, then upload `scifact-records.jsonl` on the Load page.
4. Check the search quality over HTTP: `python3 -I scripts/eval/http_search_check.py scifact`. It prints P@1 and recall@10 per mode for the test queries with judgments (2026-12-08: hybrid P@1 0.633, vector 0.623, keyword 0.543).

NFCorpus works the same way (`nfcorpus`, 3,633 records). Search ideas for SciFact: keyword `vitamin D deficiency` or `aspirin colorectal cancer`; then "More like this" on a result, and hybrid mode with the vector that it fills in. The UI does not embed typed text; vector search needs a stored record's vector or a vector from `scifact-queries.jsonl`.

## 5. Data and backups

- One directory per collection holds all its files. Only one service process may use a data directory.
- To back up: stop the service, copy the data directory (or the Docker volume), then start the service again.
- To delete all Docker data: `docker compose down -v`. This cannot be undone.

## 6. Problems

| Symptom | Cause and action |
|---|---|
| `start` says a service already answers | Another process uses `PORT`. Stop it, or set another `PORT`. |
| `401` with `code: unauthorized` | The request has no `X-API-Key` header, or the wrong key. |
| `413` with `code: payload_too_large` | The body is larger than 32 MiB. Send smaller batches. |
| `400` with `code: limit_exceeded` | More than 1,000 records in a batch, or `k` above 1,000. |
| `503` with `code: collection_unavailable` | The collection was deleted, or it failed. Check the log; a restart opens it again. |
| A warning about native access | Start the JAR with `--enable-native-access=ALL-UNNAMED`. `scripts/run.sh` and Docker do this. |
| `WARNING: Using incubator modules: jdk.incubator.vector` | Expected. The flag `--add-modules jdk.incubator.vector` turns on the fast scoring loops (ADR-0010). |
| Log: `Vector API not readable; scalar scoring loops in use` | The JVM started without `--add-modules jdk.incubator.vector`. Search works, but scans are slower (up to 3.6 times for float32). Add the flag. |
| The service does not become ready | Read `target/server.log` (or `scripts/run.sh logs --docker`). |
| Start fails: `vectordb.ui-dir has no index.html` | The UI folder is not built. Run `scripts/run.sh ui`, or unset `VECTORDB_UI_DIR`. |
| `/ui/` gives 404 | The service started without a UI folder (npm was not found). Install Node.js 24, run `scripts/run.sh ui`, and start again. |

## 7. Datasets and benchmarks

```bash
scripts/run.sh data                                  # SIFT-1M, GloVe-100, BEIR SciFact into data/
scripts/run.sh data nfcorpus fiqa                    # other sets
scripts/run.sh embed                                 # BGE embeddings of the BEIR sets (slow: FiQA took about 2.5 hours)
scripts/run.sh bench <Report> [args] [--docker]      # one report into benchmarks/reports/
```

| Report | Example arguments | Measures |
|---|---|---|
| `BaselineReport` | `--datasets sift-128-euclidean,glove-100-angular` | Exact search |
| `QuantizationReport` | `--datasets sift-128-euclidean --limit 200000`; PQ on full sets: `--limit all --name pq-quantization` | Int8 and PQ against float32 |
| `WriteThroughputReport` | `--records 20000 --dim 128` | Writes per durability mode |
| `WriteStallReport` | `--datasets sift-128-euclidean` | Upsert waits with inline and background compaction |
| `ColdReadReport` | `--datasets sift-128-euclidean` (macOS) | Search with an empty page cache |
| `AnnReport` | `--datasets sift-128-euclidean,glove-100-angular,fiqa-768-bge-base-en-v1.5` | HNSW recall against latency |
| `FilterReport` | `--datasets sift-128-euclidean` | Filtered search strategies |
| `MetadataIndexReport` | `--datasets sift-128-euclidean` | Filtered search with and without the metadata index, in one run |
| `KeywordPruningReport` | `--datasets scifact,nfcorpus,fiqa` | Keyword search speed and quality, v0.3.0 query against the current one |
| `HybridReport` | `--datasets scifact,nfcorpus,fiqa,hybrid-smoke` | Vector, keyword, and hybrid quality |
| `ScanKernelReport` | `--rounds 200` | Scan loops (scalar and Vector API, float32 and int8), round-robin in one JVM |
| `IvfReport` | `--datasets sift-128-euclidean,glove-100-angular,fiqa-768-bge-base-en-v1.5` | HNSW against IVF lists in one run |
| `NoDatabaseReport` | `--dataset sift-128-euclidean --sizes 10000,100000,1000000 --server-jar vectordb-server/target/vectordb-server-<version>.jar` (needs `scripts/setup-python.sh` for NumPy and FAISS) | NumPy, FAISS, the Java array, the core library, and the HTTP service (local only) |
| `LoadTestReport` | `--server-jar vectordb-server/target/vectordb-server-<version>.jar --dataset fiqa` | HTTP throughput and latency (local only) |

Compare numbers only within one report run: other load on the machine changes latency (lesson L20). Stop other heavy programs first: on 2026-12-08, a browser and a virtual machine made one JMH run up to 2 times slower than the next. JMH benchmarks: `java -jar vectordb-bench/target/benchmarks.jar <Benchmark>`; for example, `SegmentScanBench -f 3` compares the scalar and Vector API scan loops (`benchmarks/reports/segment-scan.md`).

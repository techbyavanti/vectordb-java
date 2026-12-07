# vectordb (Java)

A general-purpose vector database in Java 25 (LTS). The core code uses only JDK packages; its one runtime dependency is the SQLite JDBC driver.

Status: Phase 0 (foundations) is done. Phase 1 (storage) is in progress: `DurableCollection` stores
a collection in a directory and recovers after a crash (write-ahead log, SQLite records table and
manifest, memory-mapped segments, tombstones). Compaction merges small segments and drops deleted
rows. Searches run during writes, flushes, and compactions. Next is int8 quantization. See `docs/plan.md`.

## Modules

| Module | Contents |
|---|---|
| `vectordb-core` | The database library |
| `vectordb-eval` | Dataset loaders (fvecs/ivecs, ann-benchmarks, BEIR) and ranking metrics (recall@k, nDCG@10, MRR, recall@100) |
| `vectordb-bench` | JMH benchmarks and baseline reports |

## Requirements

- JDK 25 or later. Maven 3.9 or later.
- Tests run with `--enable-native-access=ALL-UNNAMED` (set in the Maven build) because the SQLite driver loads a native library.
- For datasets and metric cross-checks: [uv](https://github.com/astral-sh/uv) (it installs Python 3.12).

## Build and test

```bash
mvn -B verify          # compile, Error Prone, NullAway, tests, ArchUnit, format check, coverage
mvn spotless:apply     # format the code (Google Java Style)
./scripts/test.sh      # JDK-only core checks; ends with passed=35 failed=0
```

## Datasets and benchmarks

```bash
./scripts/setup-python.sh                        # .venv with h5py, pytrec_eval, bm25s
./scripts/datasets/fetch.sh                      # SIFT-1M, GloVe-100, BEIR SciFact into data/ (about 1 GB)

# Exact-search baseline: recall@10 and latency per dataset -> benchmarks/reports/
java -Xmx10g -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.BaselineReport \
    --datasets synthetic-gaussian,sift-128-euclidean,glove-100-angular

# JMH latency distribution
java -jar vectordb-bench/target/benchmarks.jar ExactSearchBench -p dataset=sift-128-euclidean -p limit=100000

# JMH: scan of a memory-mapped segment compared with a heap array
java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench

# Check the Java metrics against pytrec_eval on BEIR SciFact
.venv/bin/python -I scripts/eval/crosscheck_metrics.py scifact
```

## Documents

- `docs/plan.md`: the project plan.
- `docs/adr/`: architecture decisions.
- `docs/engineering-standards.md`: code rules and build checks.
- `docs/lessons-learned.md`: lessons from each phase, with evidence.

## License

MIT (see `LICENSE` when added).

# vectordb (Java)

A general-purpose vector database in Java 25 (LTS). The core code uses only JDK packages; its one runtime dependency is the SQLite JDBC driver.

Status: Phases 0 (foundations) and 1 (storage) are done: `DurableCollection` stores
a collection in a directory and recovers after a crash (write-ahead log, SQLite records table and
manifest, memory-mapped segments, tombstones). Compaction merges small segments and drops deleted
rows. Searches run during writes, flushes, and compactions. Int8 storage cuts scan data by 4 with float32
rerank, and is 2.7 times faster when the vectors are read from disk. Durability is per request (default)
or per interval (background sync every 200 ms). Next is Phase 2 (approximate and hybrid
search). See `docs/plan.md`.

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
./scripts/test.sh      # JDK-only core checks; ends with passed=37 failed=0
```

## Datasets and benchmarks

```bash
./scripts/setup-python.sh                        # .venv with h5py, pytrec_eval, bm25s, fastembed
./scripts/datasets/fetch.sh                      # SIFT-1M, GloVe-100, BEIR SciFact into data/ (about 1 GB)

# Exact-search baseline: recall@10 and latency per dataset -> benchmarks/reports/
java -Xmx10g -cp vectordb-bench/target/benchmarks.jar dev.vectordb.bench.BaselineReport \
    --datasets synthetic-gaussian,sift-128-euclidean,glove-100-angular

# JMH latency distribution
java -jar vectordb-bench/target/benchmarks.jar ExactSearchBench -p dataset=sift-128-euclidean -p limit=100000

# JMH: scan of a memory-mapped segment (float32 and int8) compared with a heap array
java -jar vectordb-bench/target/benchmarks.jar SegmentScanBench

# Int8 against float32: recall with and without rerank, latency -> benchmarks/reports/
java -Xmx8g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.QuantizationReport --datasets sift-128-euclidean,glove-100-angular --limit 200000

# Write throughput: batch sizes 1, 100, 1,000; durability per request and per interval
java -Xmx4g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.WriteThroughputReport --records 20000 --dim 128

# Cold reads (macOS): each query after the segment files are dropped from the page cache
java -Xmx10g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.ColdReadReport --datasets sift-128-euclidean,glove-100-angular

# Phase 1 against the in-memory exact baseline, measured in the same run (lesson L20)
java -Xmx10g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.Phase1Report --datasets sift-128-euclidean,glove-100-angular

# HNSW recall against latency, with an efSearch sweep -> benchmarks/reports/hnsw.md
java -Xmx10g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.AnnReport --datasets sift-128-euclidean

# Filtered search: each filter strategy at selectivities 1% to 90%
java -Xmx10g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.FilterReport --datasets sift-128-euclidean

# Hybrid search on BEIR: embed once (BAAI/bge-base-en-v1.5), then vector, keyword, and RRF
./scripts/datasets/fetch.sh nfcorpus fiqa
for d in scifact nfcorpus fiqa; do .venv/bin/python -I scripts/eval/embed_beir.py $d; done
java -Xmx8g --enable-native-access=ALL-UNNAMED -cp vectordb-bench/target/benchmarks.jar \
    dev.vectordb.bench.HybridReport --datasets scifact,nfcorpus,fiqa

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

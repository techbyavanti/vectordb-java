# References

This document lists the papers and the open-source systems that the project used, and where it used them. Each ADR names the exact source files that it read, with the date.

## Papers

| Paper | Used for |
|---|---|
| Y. A. Malkov and D. A. Yashunin, "Efficient and robust approximate nearest neighbor search using Hierarchical Navigable Small World graphs", IEEE TPAMI, 2020 ([arXiv:1603.09320](https://arxiv.org/abs/1603.09320)) | The HNSW index: levels, neighbor selection, search beam ([ADR-0004](adr/0004-approximate-index.md)) |
| G. V. Cormack, C. L. A. Clarke, and S. Büttcher, "Reciprocal rank fusion outperforms Condorcet and individual rank learning methods", SIGIR 2009 | Reciprocal Rank Fusion for hybrid search, and its constant k = 60 ([ADR-0006](adr/0006-keyword-index-and-hybrid-fusion.md)) |
| S. Robertson and H. Zaragoza, "The Probabilistic Relevance Framework: BM25 and Beyond", Foundations and Trends in Information Retrieval, 2009 | BM25 keyword ranking ([ADR-0006](adr/0006-keyword-index-and-hybrid-fusion.md)) |
| N. Thakur et al., "BEIR: A Heterogeneous Benchmark for Zero-shot Evaluation of Information Retrieval Models", NeurIPS Datasets and Benchmarks, 2021 ([arXiv:2104.08663](https://arxiv.org/abs/2104.08663)) | The relevance data sets and the published BM25 baselines ([DATA.md](DATA.md)) |
| K. Järvelin and J. Kekäläinen, "Cumulated gain-based evaluation of IR techniques", ACM TOIS, 2002 | nDCG ([EVALUATION.md](EVALUATION.md)) |
| M. Aumüller, E. Bernhardsson, and A. Faithfull, "ANN-Benchmarks: A benchmarking tool for approximate nearest neighbor algorithms", Information Systems, 2020 ([arXiv:1807.05614](https://arxiv.org/abs/1807.05614)) | The SIFT and GloVe files and the tie-aware recall rule |
| H. Jégou, M. Douze, and C. Schmid, "Product quantization for nearest neighbor search", IEEE TPAMI, 2011 | The SIFT-1M data set; product quantization as a deferred alternative ([ADR-0005](adr/0005-quantization.md)) |
| J. Pennington, R. Socher, and C. D. Manning, "GloVe: Global Vectors for Word Representation", EMNLP 2014 | The GloVe-100 data set |
| S. Xiao et al., "C-Pack: Packed Resources For General Chinese Embeddings" (the BGE models), 2023 ([arXiv:2309.07597](https://arxiv.org/abs/2309.07597)) | The `bge-base-en-v1.5` embedding model |
| P. O'Neil, E. Cheng, D. Gawlick, and E. O'Neil, "The log-structured merge-tree (LSM-tree)", Acta Informatica, 1996 | Background for the log, memtable, and immutable segment design, which follows LevelDB, RocksDB, and Lucene ([ADR-0001](adr/0001-persistence-design.md)) |

## Open-source systems

| System | What the project took from it | Where |
|---|---|---|
| [Apache Lucene](https://github.com/apache/lucene) | One HNSW graph per segment, the neighbor-list repair rule, tiered merges, carried deletes in background merges, the visit limit of filtered graph search, the Vector API path loaded at run time, `IndexOrDocValuesQuery` | ADR-0001, ADR-0004, ADR-0010 |
| [hnswlib](https://github.com/nmslib/hnswlib) | The HNSW parameters (`M`, `ef_construction`) and the neighbor-selection heuristic | ADR-0004 |
| [JVector](https://github.com/datastax/jvector) | Compared for graph design and native scoring; the PQ k-means iterations and uneven sub-vectors | ADR-0004, ADR-0005, ADR-0010 |
| [LevelDB](https://github.com/google/leveldb) and [RocksDB](https://github.com/facebook/rocksdb) | Log frame checksums, group commit, one log file per memtable | ADR-0001 |
| [SQLite](https://sqlite.org/) | The records table, the manifest, FTS5 with `bm25()`, `fts5vocab`, and `ORDER BY rank` | ADR-0003, ADR-0006 |
| [Qdrant](https://github.com/qdrant/qdrant) | The resource layout of the HTTP API, the scroll API, payload indexes and the cardinality plan, weighted RRF, int8 scoring with an 8-bit query, the web UI served by the server | ADR-0004, ADR-0006, ADR-0009, ADR-0010, ADR-0011 |
| [Weaviate](https://github.com/weaviate/weaviate) | Filterable indexes by default, the cursor API, hybrid search with `alpha` | ADR-0004, ADR-0006, ADR-0009 |
| [Chroma](https://github.com/chroma-core/chroma) | The metadata schema in SQLite, the filter syntax (`$eq`, `$in`, `$and`, ...), a pool of read connections | ADR-0003, ADR-0006, ADR-0009 |
| [Milvus](https://github.com/milvus-io/milvus) | Scalar index types for filters; IVF parameters and the interim index of growing segments | ADR-0004 |
| [pgvector](https://github.com/pgvector/pgvector) | The IVF list count guide, spherical k-means for cosine and inner product | ADR-0004 |
| [LanceDB](https://github.com/lancedb/lance) | IVF partition size and training sample | ADR-0004 |
| [Elasticsearch](https://github.com/elastic/elasticsearch) | The RRF retriever and its weights, durability per request and per interval | ADR-0001, ADR-0006 |
| [PostgreSQL](https://www.postgresql.org/) | Asynchronous commit (durability per interval) | ADR-0001 |
| [FAISS](https://github.com/facebookresearch/faiss) | Compared for scan kernels; the k-means defaults of IVF and PQ; the PQ table scan; the exact and HNSW baselines of the report of when a database is not needed (`faiss-cpu` 1.16.1) | ADR-0004, ADR-0005, ADR-0010, ADR-0013 |
| [pytrec_eval](https://github.com/cvangysel/pytrec_eval) ([trec_eval](https://github.com/usnistgov/trec_eval)) | The reference for the Java ranking metrics | [metrics-crosscheck.md](../benchmarks/reports/metrics-crosscheck.md) |
| [Qdrant web UI](https://github.com/qdrant/qdrant-web-ui), [elasticvue](https://github.com/cars10/elasticvue), Kibana Console | The web UI delivery and the request console; the browser test setup of elasticvue | ADR-0011, ADR-0012 |
| [Grafana](https://github.com/grafana/grafana), [Kibana](https://github.com/elastic/kibana) | The browser test tool and its version | ADR-0012 |

## Tools

| Tool | Used for |
|---|---|
| [google-java-format](https://github.com/google/google-java-format), [Error Prone](https://github.com/google/error-prone), [NullAway](https://github.com/uber/NullAway), [JSpecify](https://github.com/jspecify/jspecify), [ArchUnit](https://github.com/TNG/ArchUnit) | Format and static analysis ([ADR-0008](adr/0008-code-standards-and-static-analysis.md)) |
| [JMH](https://github.com/openjdk/jmh) | Micro-benchmarks of the scan loops |
| [Playwright](https://github.com/microsoft/playwright) | The browser test of the web UI in CI ([ADR-0012](adr/0012-browser-test-in-ci.md)) |
| [fastembed](https://github.com/qdrant/fastembed) | The BGE embeddings of the BEIR sets |
| *Effective Java*, 3rd edition (J. Bloch) | API design, immutability, exceptions |

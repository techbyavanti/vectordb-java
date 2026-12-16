# Data

This document lists the data sets that the project uses, their sizes, and their limits. The data is not in the repository: `scripts/run.sh data` and `scripts/run.sh embed` download and prepare it in `data/`, which git ignores. [runbook.md](runbook.md) gives the steps.

## Data sets

### Vector sets (speed and recall)

| Data set | Source | Vectors | Queries | Dimensions | Metric | Ground truth |
|---|---|---|---|---|---|---|
| SIFT-1M (`sift-128-euclidean`) | [ann-benchmarks](https://github.com/erikbern/ann-benchmarks) | 1,000,000 | 10,000 | 128 | L2 | 100 nearest neighbors per query |
| GloVe-100 (`glove-100-angular`) | [ann-benchmarks](https://github.com/erikbern/ann-benchmarks) | 1,183,514 | 10,000 | 100 | Cosine | 100 nearest neighbors per query |
| FiQA-768 (`fiqa-768-bge-base-en-v1.5`) | BEIR FiQA, embedded with BGE-base by this project | 57,638 | 6,648 | 768 | Cosine | Exact search in the same run |

SIFT and GloVe come as HDF5 files. `scripts/datasets/hdf5_to_vecs.py` converts them to the `.fvecs` and `.ivecs` formats that `vectordb-eval` reads. FiQA-768 adds a modern text-embedding size to the two classic sets.

### Relevance sets (search quality)

| Data set | Source | Documents | Queries in the file | Test queries with judgments | Domain |
|---|---|---|---|---|---|
| SciFact | [BEIR](https://github.com/beir-cellar/beir) | 5,183 | 1,109 | 300 | Scientific claims |
| NFCorpus | [BEIR](https://github.com/beir-cellar/beir) | 3,633 | 3,237 | 323 | Medical questions |
| FiQA | [BEIR](https://github.com/beir-cellar/beir) | 57,638 | 6,648 | 648 | Financial questions |
| hybrid-smoke | Written for this project (`benchmarks/hybrid-smoke`) | 30 | 24 | 24 | 8 keyword-heavy, 8 meaning-heavy, and 8 mixed queries |

The record text is the title and the text of each BEIR document. Only test queries with judgments are measured ([lesson L32](lessons-learned.md)).

### Embeddings

`scripts/eval/embed_beir.py` embeds the BEIR documents and queries with `BAAI/bge-base-en-v1.5` (768 dimensions) through `fastembed`. Queries get the instruction prefix that the model card prescribes. The output (`data/beir/<set>/emb-bge-base-en-v1.5/`) records the model name, the query instruction, and the `fastembed` version.

`scripts/datasets/beir_to_jsonl.py` writes a BEIR set with its embeddings as a JSON Lines file, to load through the web UI.

## Metadata used in benchmarks

The vector sets have no metadata. The filter reports add a synthetic field: `bucket = row % 100`. A filter `bucket < p` then keeps exactly p% of the rows and does not depend on the vectors. The field is periodic in write order on purpose: it found a sampling error that random metadata would hide ([lesson L22](lessons-learned.md)).

## Limits

- **SIFT and GloVe are older vector types.** SIFT holds image descriptors and GloVe holds word vectors. FiQA-768 adds one modern embedding set, but the HNSW settings were tuned mostly on SIFT.
- **SIFT has duplicate vectors.** Recall counts ties, as ann-benchmarks does, so a correct result with an equal score is not a miss.
- **BEIR sets are small.** SciFact and NFCorpus have a few thousand documents. They measure relevance, not speed at scale.
- **One embedding model.** All relevance results use BGE-base. Another model can change which search mode wins; the hybrid weights were selected for this model.
- **Synthetic filter metadata.** Real metadata is often correlated with the vectors. The `bucket` field is not, so the filter results show the cost of the filter alone.
- **BM25 differs from Elasticsearch.** SQLite FTS5 uses its own tokenizer. On FiQA, BM25 gives nDCG@10 0.234 here and 0.236 in the BEIR paper.

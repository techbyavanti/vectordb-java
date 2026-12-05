# ADR-0006: Keyword index (BM25) and hybrid fusion (RRF)

Status: Accepted
Date: 2026-12-04

## Context

Vector search finds records with a similar meaning. It can miss exact terms, such as product codes or rare names. Keyword search (BM25) finds exact terms, but it misses paraphrases. Hybrid search combines both ranked lists.

## Decision

### Record text

- `VectorRecord` has an optional `text` field (Phase 1). It is stored in the WAL and the records table (ADR-0003).

### Keyword index

- One SQLite FTS5 table holds the text of all records, including memtable records. Rows are keyed by record ID.
- Upsert and delete change the FTS5 rows in the same transaction as the records table.
- Score: FTS5 `bm25()` with k1 = 1.2 and b = 0.75. SQLite returns lower values for better matches. The code negates them so that a higher value is better.
- Tokenizer: `unicode61` with case folding and diacritics removed. Optional `porter` stemming, set per collection.

### Hybrid fusion

- Reciprocal Rank Fusion (RRF). For each document, the fused score is the sum over the ranked lists of `1 / (k + rank)`, where rank starts at 1.
- Default `k = 60`.
- Fusion uses ranks only. BM25 scores and vector scores do not need the same scale.
- Each list gives its top `candidateK` results (default 100). The final list returns the top `k`.

### Query modes

- `vector`, `keyword`, and `hybrid`.

## Evaluation

- Datasets with relevance judgments: BEIR SciFact, NFCorpus, and FiQA.
- One fixed embedding model. Embeddings are computed offline.
- Report nDCG@10 and recall@100 for each dataset and mode.
- Sweep RRF `k` and `candidateK`.
- A small hand-built set (keyword-heavy, meaning-heavy, and mixed queries) is a smoke test only.
- The results decide. The plan does not assume that hybrid wins on every dataset.

## Consequences

- One index gives one set of corpus statistics (IDF). Keyword scores from all records can be compared.
- Text and metadata commit together. A crash test covers this.
- Records without text never match in keyword mode.

## Alternatives considered

- **A separate in-memory BM25 scorer for the memtable.** Its IDF differs from FTS5, so keyword mode cannot merge its scores with FTS5 scores. Rejected.
- **A separate Lucene index.** Strong text search, but a second durable store and a second commit protocol. Rejected for this version.
- **A weighted sum of scores (alpha blend).** Needs score normalization for each query. Possible later.

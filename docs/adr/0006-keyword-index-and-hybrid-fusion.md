# ADR-0006: Keyword index (BM25) and hybrid fusion (RRF)

Status: Accepted
Date: 2026-12-07

## Context

Vector search finds records with a similar meaning. It can miss exact terms, such as product codes or rare names. Keyword search (BM25) finds exact terms, but it misses paraphrases. Hybrid search combines both ranked lists.

## Open-source designs compared

Sources read on 2026-12-07: SQLite `ext/fts5/fts5_aux.c` (the `bm25()` function) and the FTS5 documentation; the Elasticsearch RRF retriever reference; the Qdrant hybrid-query documentation; the Weaviate hybrid-search documentation. Chroma's schema (ADR-0003) was read on 2026-12-06.

| Topic | Elasticsearch | Qdrant | Weaviate | Chroma | This project |
|---|---|---|---|---|---|
| Keyword index | Lucene, BM25 | Sparse vectors | Inverted index, BM25 | FTS5 table (trigram tokenizer), used as a `$contains` filter, not for ranking | FTS5, ranked with `bm25()` |
| Fusion | `rrf` retriever, `rank_constant` default 60 | `fusion: rrf` over prefetch lists | `relativeScoreFusion` (default from 1.24, normalized scores) or `rankedFusion` | None | RRF, k = 60 |
| Candidates per list | `rank_window_size` | Prefetch `limit` (100 in the tuning example) | Not compared | Not applicable | `candidateK`, default 100 |

FTS5 `bm25()` (from `fts5_aux.c`): `idf = ln((N - n + 0.5) / (n + 0.5))`, set to 1e-6 when it is 0 or less; `k1 = 1.2`, `b = 0.75`; the function returns the score negated. Lucene uses `ln(1 + (N - n + 0.5) / (n + 0.5))`, which is never negative. So in FTS5 a term that is in more than half of the records adds almost nothing.

## Decision

### Record text

- `VectorRecord` has an optional `text` field. It is stored in the WAL and the records table (ADR-0003).

### Keyword index

- One FTS5 table, `records_fts`, holds the text of all records, including memtable records. It is a contentless-delete table (`content=''`, `contentless_delete=1`, SQLite 3.43 and later) keyed by the records-table key, so the text is not stored twice, and a delete needs only the key.
- Triggers on the records table keep it in step, in the same transaction as the records-table change: an insert with text adds a row; a change of the text deletes the old row and adds the new one; a removed record deletes its row. A delete sets the text to NULL, so exactly the live records with text are indexed, and `N` in BM25 counts only them.
- Schema version 2 adds the table and the triggers, and indexes the text of existing records.
- Tokenizer: `unicode61` with case folding and diacritics removed (`remove_diacritics 2`). Stemming is not used.
- Query: free text is split into terms as `unicode61` splits it (Unicode categories `L*`, `N*`, `Co`). Each term is quoted, and the terms are joined with `OR`. So FTS5 operators and punctuation in user text are literal, and no user text is a syntax error.
- Score: FTS5 `bm25()` negated, so that higher is better.
- `DurableCollection.searchKeyword(query, k, filter)` reads matches in rank order and applies the filter until it has `k` results.
- The keyword index is in SQLite, which only the writer uses, so keyword search takes the writer lock. A compaction that builds a graph therefore delays keyword search.

### Hybrid fusion

- Reciprocal Rank Fusion (RRF). For each record, the fused score is the sum over the ranked lists that contain it of `1 / (k + rank)`, where rank starts at 1. Default `k = 60`.
- Fusion uses ranks only. BM25 scores and vector scores do not need the same scale.
- Each list gives its top `candidateK` results (default 100), with the same filter. The final list returns the top `k`.
- Ties are broken by the best rank in any list, then by record ID.
- The vector and keyword searches run one after the other, not on one snapshot. A write between them can be in one list only.

### Query modes

- `vector` (`search`), `keyword` (`searchKeyword`), and `hybrid` (`searchHybrid`).

## Evaluation

- Datasets with relevance judgments: BEIR SciFact, NFCorpus, and FiQA.
- One fixed embedding model. Embeddings are computed offline.
- Report nDCG@10 and recall@100 for each dataset and mode.
- Sweep RRF `k` and `candidateK`.
- A small hand-built set (keyword-heavy, meaning-heavy, and mixed queries) is a smoke test only.
- The results decide. The plan does not assume that hybrid wins on every dataset.

## Consequences

- One index gives one set of corpus statistics (IDF). Keyword scores from all records can be compared.
- Text and metadata commit together. A crash test covers this: after a crash between the WAL force and the records-table write, the replay restores both, and keyword search finds the text.
- Records without text never match in keyword mode.
- Tests: BM25 scores equal a hand-computed reference (FTS5 formula, 5 records); the index follows upserts, text changes, deletes, older versions, and the flush purge (FTS5 integrity check, and the indexed rows equal the records with text); a version-1 database is indexed when it opens; user text with FTS5 syntax is not an error; RRF scores equal a hand-computed example.

## Alternatives considered

- **External-content FTS5 table over `records.text`.** No second copy of the text either, but a delete must repeat the exact old text, and the FTS5 integrity check expects every records row (also rows without text) in the index. Indexing rows without text would add them to `N`. Rejected.
- **A separate in-memory BM25 scorer for the memtable.** Its IDF differs from FTS5, so keyword mode cannot merge its scores with FTS5 scores. Rejected.
- **A separate Lucene index.** Strong text search, but a second durable store and a second commit protocol. Rejected for this version.
- **Pass the user's query to FTS5 as it is.** Users get the FTS5 query syntax, but ordinary text such as `C++ (beta)` is a syntax error. Rejected.
- **A weighted sum of normalized scores (Weaviate `relativeScoreFusion`).** Needs score normalization for each query. Possible later, if the BEIR measurements show a gain.

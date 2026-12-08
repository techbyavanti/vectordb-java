# ADR-0006: Keyword index (BM25) and hybrid fusion (RRF)

Status: Accepted
Date: 2026-12-07

## Context

Vector search finds records with a similar meaning. It can miss exact terms, such as product codes or rare names. Keyword search (BM25) finds exact terms, but it misses paraphrases. Hybrid search combines both ranked lists.

## Open-source designs compared

Sources read on 2026-12-07: SQLite `ext/fts5/fts5_aux.c` (the `bm25()` function) and the FTS5 documentation; the Elasticsearch RRF retriever reference and the Elastic weighted-RRF article; the Qdrant hybrid-query documentation and its hybrid-search tuning guide; the Weaviate hybrid-search documentation. Chroma's schema (ADR-0003) was read on 2026-12-06. For faster keyword search, read on 2026-12-08: the FTS5 documentation on `fts5vocab`, `rank`, and sorted queries; Lucene `MaxScoreBulkScorer` and `WANDScorer` (top-k pruning).

| Topic | Elasticsearch | Qdrant | Weaviate | Chroma | This project |
|---|---|---|---|---|---|
| Keyword index | Lucene, BM25 | Sparse vectors | Inverted index, BM25 | FTS5 table (trigram tokenizer), used as a `$contains` filter, not for ranking | FTS5, ranked with `bm25()` |
| Fusion | `rrf` retriever, `rank_constant` default 60 | `rrf` over prefetch lists, `k` settable | `relativeScoreFusion` (default from 1.24, normalized scores) or `rankedFusion` | None | Weighted RRF, k = 10 |
| List weights | `weight` per child retriever, default 1.0 | `rrf.weights`, one per prefetch (from 1.17), default equal | `alpha` between keyword and vector | Not applicable | Vector 1, keyword 0.4 (measured) |
| Candidates per list | `rank_window_size` | Prefetch `limit` (100 in the tuning example) | Not compared | Not applicable | `candidateK`, default 100 |

Elasticsearch and Qdrant use the same weighted formula: each list adds `weight / (k + rank)`. Qdrant's tuning guide says that no fusion setting is best in general, and that weights are tuned last, on an evaluation set.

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
- Common terms (`TermPruning.COMMON_TERMS`, the default): a query term that is in at least half of the records is left out of the match when another term stays. FTS5 gives such a term an IDF of 1e-6, so it adds almost nothing to a score, but in an `OR` query it makes almost every record match, and FTS5 scores every match. Lucene and Elasticsearch skip such work with top-k pruning (MaxScore, WAND), which FTS5 does not have; leaving out a term with an IDF of 1e-6 has almost the same effect, and the result differs only by those near-zero scores. The record count of each term comes from an `fts5vocab` table (schema version 3) and is cached per connection until `PRAGMA data_version` shows a commit by another connection. Records that match only common terms are not returned; a query of only common terms keeps all its terms.
- Order: `ORDER BY rank` (`rank` is `bm25()` by default). FTS5 then sorts the matches itself, and the join with the records table runs only for the rows that are read. `ORDER BY bm25(records_fts)` made SQLite join every match and sort in a temporary B-tree (`EXPLAIN QUERY PLAN`).
- Keyword search runs on a bounded pool of read-only SQLite connections (`KeywordReader`, `PRAGMA query_only = ON`; one connection per processor, at most 8). SQLite in WAL mode lets these readers run in parallel with each other and with the one writer, and each search sees the last committed records-table state. Keyword search does not take the writer lock, so writes, flushes, and graph builds do not delay it. Chroma uses one read connection per thread (`PerThreadPool` in `chromadb/db/impl/sqlite_pool.py`, read on 2026-12-07); with virtual threads that would not be bounded, so this project uses a fixed pool. `close()` waits for the searches that are running.

### Hybrid fusion

- Weighted Reciprocal Rank Fusion (RRF). For each record, the fused score is the sum over the ranked lists that contain it of `weight / (k + rank)`, where rank starts at 1. A list with weight 0 is left out.
- Defaults (`FusionOptions.DEFAULT`): `k = 10`, vector weight 1, keyword weight 0.4, `candidateK = 100`. The BEIR measurements below set them. Every value can be set for each query.
- Fusion uses ranks only. BM25 scores and vector scores do not need the same scale.
- Each list gives its top `candidateK` results, with the same filter. The final list returns the top `k`.
- Ties are broken by the best rank in any list, then by record ID.
- The vector and keyword searches run one after the other, not on one snapshot. A write between them can be in one list only.

### Query modes

- `vector` (`search`), `keyword` (`searchKeyword`), and `hybrid` (`searchHybrid`).

## Evaluation

- Datasets with relevance judgments: BEIR SciFact, NFCorpus, and FiQA (test split).
- Embedding model: BAAI/bge-base-en-v1.5 (768 dimensions), computed offline with fastembed (`scripts/eval/embed_beir.py`). Queries get the model's retrieval instruction; documents ("title text") do not.
- Vector search is exact (graphs off), so the numbers measure the query modes, not HNSW recall.
- Report: `benchmarks/reports/hybrid-beir.md` (`HybridReport`). nDCG@10 and recall@100 for each dataset and mode; a sweep of RRF `k` (10, 30, 60, 100) and `candidateK` (100, 200, 400) with equal weights; a sweep of the keyword weight (0.2 to 0.8) at `k` 10 and 60.
- A hand-built smoke set (`benchmarks/hybrid-smoke`: 30 documents, 24 queries, 8 each keyword-heavy, meaning-heavy, and mixed) gets one row for each query type. It is a smoke test only.

### Results (nDCG@10)

| Dataset | Queries | Vector | Keyword | RRF k = 60, equal weights | Best equal-weight RRF | Default: k = 10, keyword weight 0.4 |
|---|---|---|---|---|---|---|
| SciFact | 300 | 0.743 | 0.668 | 0.719 | 0.734 (k = 10, 400) | **0.757** |
| NFCorpus | 323 | 0.374 | 0.307 | 0.368 | 0.372 (k = 10, 400) | **0.379** |
| FiQA | 648 | 0.407 | 0.234 | 0.354 | 0.378 (k = 10, 400) | **0.408** |

- The single modes agree with the published BEIR numbers for BM25 and BGE-base (for example, BM25 on FiQA: 0.234 here, 0.236 published).
- Equal-weight RRF is worse than vector search alone on all three datasets. A smaller `k` helps; more candidates change nDCG@10 by at most 0.003.
- With weights, RRF is better than vector search alone on all three datasets, by 0.001 to 0.014. The gain is small.
- Keyword weight 0.4 was the best on SciFact and FiQA, and within 0.0003 of the best (0.6) on NFCorpus. The weights were measured on the test queries, so the numbers are optimistic. A choice made on any two datasets is 0.4, so the choice does not depend on one dataset.
- Recall@100: against vector search alone, the default changes it by −0.0001 (FiQA) to +0.008 (NFCorpus).
- Smoke set, default fusion: keyword-heavy 0.954 (vector 0.954, keyword 1.000), meaning-heavy 1.000 (keyword 0.457), mixed 0.981 (vector 1.000). In the one keyword query that fails, "Tuyen", two documents name Lake Tuyen and only one is judged relevant; both vector and hybrid search rank the other one first.
- Latency at depth 400 (warm, one thread, before the changes below): keyword search on FiQA (57,638 documents) had a p50 of 51.8 ms, and exact vector search 19.1 ms. FTS5 scores every match of the `OR` query before it sorts.

### Results of term pruning and rank order

Report: `benchmarks/reports/keyword-pruning.md` (`KeywordPruningReport`): the v0.3.0 query, the new query with every term, and the new query with common terms left out, alternating per query on the same index, depth 100.

| Dataset | v0.3.0 p50 (p95) | All terms, rank order | Common terms left out | nDCG@10 |
|---|---|---|---|---|
| SciFact | 5.5 ms (11.9) | 4.8 ms (11.6) | 1.8 ms (3.8) | 0.6683 in all three |
| NFCorpus | 0.30 ms (3.3) | 0.36 ms (2.8) | 0.30 ms (1.2) | 0.3071 in all three |
| FiQA | 49.4 ms (83.7) | 44.1 ms (83.8) | 16.6 ms (37.0) | 0.2342 in all three |

- FiQA keyword search is 2.98 times faster at p50 and 2.26 times at p95; nDCG@10 is the same on all three datasets, and recall@100 changes by at most 0.0001.

## Consequences

- One index gives one set of corpus statistics (IDF). Keyword scores from all records can be compared.
- Text and metadata commit together. A crash test covers this: after a crash between the WAL force and the records-table write, the replay restores both, and keyword search finds the text.
- Records without text never match in keyword mode.
- With a strong embedding model, hybrid search adds little to general relevance. Its use is queries with exact terms, such as codes and names. The best keyword weight depends on the embedding model, so applications with another model must measure it again.
- A typical FiQA query matches 56,891 of 57,638 documents when its common terms stay; merging the FTS5 segments (`optimize`) does not change the cost (77.8 against 78.7 ms), but leaving out the common terms does (above).
- A term whose case-folded form differs from the FTS5 form is not found in the vocabulary, so it stays in the query: a mismatch costs speed, never results.
- Tests: BM25 scores equal a hand-computed reference (FTS5 formula, 5 records, no pruning); common terms are left out only when another term stays, and the counts are read again after a commit; the index follows upserts, text changes, deletes, older versions, and the flush purge (FTS5 integrity check, and the indexed rows equal the records with text); a version-1 database is indexed when it opens; user text with FTS5 syntax is not an error; RRF scores equal hand-computed examples, with and without weights; a keyword weight of 0 gives the vector order.

## Alternatives considered

- **External-content FTS5 table over `records.text`.** No second copy of the text either, but a delete must repeat the exact old text, and the FTS5 integrity check expects every records row (also rows without text) in the index. Indexing rows without text would add them to `N`. Rejected.
- **A separate in-memory BM25 scorer for the memtable.** Its IDF differs from FTS5, so keyword mode cannot merge its scores with FTS5 scores. Rejected.
- **Keyword search on the writer's connection, under the writer lock.** Simple, but the HTTP load test measured that keyword and hybrid search then do not scale: 8 clients reached 7.0 QPS, against 8.5 QPS with 1 client. Rejected.
- **A separate Lucene index.** Strong text search, but a second durable store and a second commit protocol. Rejected for this version.
- **Pass the user's query to FTS5 as it is.** Users get the FTS5 query syntax, but ordinary text such as `C++ (beta)` is a syntax error. Rejected.
- **Equal-weight RRF with `k = 60` (the Elasticsearch default).** Worse than vector search alone on all three BEIR datasets (above). Rejected as the default; it can be set for each query.
- **A weighted sum of normalized scores (Weaviate `relativeScoreFusion`).** Needs score normalization for each query. Not measured; weighted RRF already beats vector search alone on all three datasets.

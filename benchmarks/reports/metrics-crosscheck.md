# Metrics cross-check: Java EvalCli vs pytrec_eval (scifact)

Generated: 2026-12-04T22:21:45.332895+00:00

- Queries: 300
- Run: bm25s 0.2.6, English stop words, Snowball stemmer, top 100
- Tolerance per query and measure: 1e-09
- Result: PASS

| Measure | pytrec_eval mean | Java mean | Max abs diff (per query) |
|---|---|---|---|
| ndcg_cut_10 | 0.687360 | 0.687360 | 8.33e-17 |
| recip_rank | 0.653919 | 0.653919 | 0.00e+00 |
| recall_100 | 0.912667 | 0.912667 | 0.00e+00 |

Java MRR@10 (no pytrec_eval equivalent): 0.650340

Reference: the BEIR paper reports BM25 (Elasticsearch) nDCG@10 = 0.665 on scifact. This run gives 0.687. The tokenizers differ, so a small gap is expected. This number checks that the run is sane; the pass/fail result above checks the metric code.

# Hybrid search on BEIR: vector, keyword (BM25), and RRF

Generated: 2026-12-08T02:51:15.721243Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 8192
- jvm_args: [-Xmx8g, --enable-native-access=ALL-UNNAMED]

## Parameters

- embedding model: BAAI/bge-base-en-v1.5 (fastembed, scripts/eval/embed_beir.py)
- split: test
- result depth: 100
- vector search: exact (graphs off), cosine
- keyword search: FTS5 bm25(), unicode61, diacritics removed, no stemming

## Results

| dataset | query type | queries | mode | rrf k | candidateK | keyword weight | nDCG@10 | recall@100 | p50 ms (depth 400) |
|---|---|---|---|---|---|---|---|---|---|
| scifact | all | 300 | vector | - | - | - | 0.7427 | 0.9633 | 1.9154 |
| scifact | all | 300 | keyword | - | - | - | 0.6683 | 0.8859 | 6.0164 |
| scifact | all | 300 | hybrid | 10 | 100 | 1.0000 | 0.7326 | 0.9693 | - |
| scifact | all | 300 | hybrid | 10 | 200 | 1.0000 | 0.7316 | 0.9693 | - |
| scifact | all | 300 | hybrid | 10 | 400 | 1.0000 | 0.7335 | 0.9693 | - |
| scifact | all | 300 | hybrid | 30 | 100 | 1.0000 | 0.7251 | 0.9693 | - |
| scifact | all | 300 | hybrid | 30 | 200 | 1.0000 | 0.7241 | 0.9693 | - |
| scifact | all | 300 | hybrid | 30 | 400 | 1.0000 | 0.7259 | 0.9693 | - |
| scifact | all | 300 | hybrid | 60 | 100 | 1.0000 | 0.7191 | 0.9693 | - |
| scifact | all | 300 | hybrid | 60 | 200 | 1.0000 | 0.7211 | 0.9733 | - |
| scifact | all | 300 | hybrid | 60 | 400 | 1.0000 | 0.7221 | 0.9733 | - |
| scifact | all | 300 | hybrid | 100 | 100 | 1.0000 | 0.7191 | 0.9693 | - |
| scifact | all | 300 | hybrid | 100 | 200 | 1.0000 | 0.7212 | 0.9733 | - |
| scifact | all | 300 | hybrid | 100 | 400 | 1.0000 | 0.7212 | 0.9700 | - |
| scifact | all | 300 | hybrid | 10 | 100 | 0.2000 | 0.7539 | 0.9693 | - |
| scifact | all | 300 | hybrid | 10 | 100 | 0.4000 | 0.7571 | 0.9693 | - |
| scifact | all | 300 | hybrid | 10 | 100 | 0.6000 | 0.7498 | 0.9693 | - |
| scifact | all | 300 | hybrid | 10 | 100 | 0.8000 | 0.7427 | 0.9660 | - |
| scifact | all | 300 | hybrid | 60 | 100 | 0.2000 | 0.7450 | 0.9633 | - |
| scifact | all | 300 | hybrid | 60 | 100 | 0.4000 | 0.7385 | 0.9733 | - |
| scifact | all | 300 | hybrid | 60 | 100 | 0.6000 | 0.7291 | 0.9693 | - |
| scifact | all | 300 | hybrid | 60 | 100 | 0.8000 | 0.7236 | 0.9660 | - |
| nfcorpus | all | 323 | vector | - | - | - | 0.3739 | 0.3360 | 1.3423 |
| nfcorpus | all | 323 | keyword | - | - | - | 0.3072 | 0.2331 | 0.6925 |
| nfcorpus | all | 323 | hybrid | 10 | 100 | 1.0000 | 0.3702 | 0.3314 | - |
| nfcorpus | all | 323 | hybrid | 10 | 200 | 1.0000 | 0.3713 | 0.3363 | - |
| nfcorpus | all | 323 | hybrid | 10 | 400 | 1.0000 | 0.3715 | 0.3362 | - |
| nfcorpus | all | 323 | hybrid | 30 | 100 | 1.0000 | 0.3689 | 0.3314 | - |
| nfcorpus | all | 323 | hybrid | 30 | 200 | 1.0000 | 0.3702 | 0.3371 | - |
| nfcorpus | all | 323 | hybrid | 30 | 400 | 1.0000 | 0.3700 | 0.3402 | - |
| nfcorpus | all | 323 | hybrid | 60 | 100 | 1.0000 | 0.3679 | 0.3314 | - |
| nfcorpus | all | 323 | hybrid | 60 | 200 | 1.0000 | 0.3677 | 0.3365 | - |
| nfcorpus | all | 323 | hybrid | 60 | 400 | 1.0000 | 0.3683 | 0.3405 | - |
| nfcorpus | all | 323 | hybrid | 100 | 100 | 1.0000 | 0.3672 | 0.3314 | - |
| nfcorpus | all | 323 | hybrid | 100 | 200 | 1.0000 | 0.3676 | 0.3351 | - |
| nfcorpus | all | 323 | hybrid | 100 | 400 | 1.0000 | 0.3680 | 0.3384 | - |
| nfcorpus | all | 323 | hybrid | 10 | 100 | 0.2000 | 0.3776 | 0.3420 | - |
| nfcorpus | all | 323 | hybrid | 10 | 100 | 0.4000 | 0.3787 | 0.3437 | - |
| nfcorpus | all | 323 | hybrid | 10 | 100 | 0.6000 | 0.3790 | 0.3434 | - |
| nfcorpus | all | 323 | hybrid | 10 | 100 | 0.8000 | 0.3748 | 0.3389 | - |
| nfcorpus | all | 323 | hybrid | 60 | 100 | 0.2000 | 0.3754 | 0.3360 | - |
| nfcorpus | all | 323 | hybrid | 60 | 100 | 0.4000 | 0.3695 | 0.3380 | - |
| nfcorpus | all | 323 | hybrid | 60 | 100 | 0.6000 | 0.3675 | 0.3436 | - |
| nfcorpus | all | 323 | hybrid | 60 | 100 | 0.8000 | 0.3674 | 0.3414 | - |
| fiqa | all | 648 | vector | - | - | - | 0.4065 | 0.7410 | 19.1334 |
| fiqa | all | 648 | keyword | - | - | - | 0.2342 | 0.5175 | 51.7789 |
| fiqa | all | 648 | hybrid | 10 | 100 | 1.0000 | 0.3773 | 0.7150 | - |
| fiqa | all | 648 | hybrid | 10 | 200 | 1.0000 | 0.3773 | 0.7125 | - |
| fiqa | all | 648 | hybrid | 10 | 400 | 1.0000 | 0.3775 | 0.7117 | - |
| fiqa | all | 648 | hybrid | 30 | 100 | 1.0000 | 0.3611 | 0.7150 | - |
| fiqa | all | 648 | hybrid | 30 | 200 | 1.0000 | 0.3622 | 0.7141 | - |
| fiqa | all | 648 | hybrid | 30 | 400 | 1.0000 | 0.3633 | 0.7144 | - |
| fiqa | all | 648 | hybrid | 60 | 100 | 1.0000 | 0.3541 | 0.7150 | - |
| fiqa | all | 648 | hybrid | 60 | 200 | 1.0000 | 0.3516 | 0.7122 | - |
| fiqa | all | 648 | hybrid | 60 | 400 | 1.0000 | 0.3526 | 0.7082 | - |
| fiqa | all | 648 | hybrid | 100 | 100 | 1.0000 | 0.3505 | 0.7150 | - |
| fiqa | all | 648 | hybrid | 100 | 200 | 1.0000 | 0.3474 | 0.7146 | - |
| fiqa | all | 648 | hybrid | 100 | 400 | 1.0000 | 0.3486 | 0.7072 | - |
| fiqa | all | 648 | hybrid | 10 | 100 | 0.2000 | 0.4063 | 0.7472 | - |
| fiqa | all | 648 | hybrid | 10 | 100 | 0.4000 | 0.4081 | 0.7409 | - |
| fiqa | all | 648 | hybrid | 10 | 100 | 0.6000 | 0.4037 | 0.7330 | - |
| fiqa | all | 648 | hybrid | 10 | 100 | 0.8000 | 0.3942 | 0.7178 | - |
| fiqa | all | 648 | hybrid | 60 | 100 | 0.2000 | 0.3990 | 0.7410 | - |
| fiqa | all | 648 | hybrid | 60 | 100 | 0.4000 | 0.3857 | 0.7449 | - |
| fiqa | all | 648 | hybrid | 60 | 100 | 0.6000 | 0.3719 | 0.7427 | - |
| fiqa | all | 648 | hybrid | 60 | 100 | 0.8000 | 0.3635 | 0.7283 | - |
| hybrid-smoke | all | 24 | vector | - | - | - | 0.9846 | 1.0000 | 0.0238 |
| hybrid-smoke | all | 24 | keyword | - | - | - | 0.8029 | 0.8542 | 0.0839 |
| hybrid-smoke | keyword | 8 | vector | - | - | - | 0.9539 | 1.0000 | - |
| hybrid-smoke | keyword | 8 | keyword | - | - | - | 1.0000 | 1.0000 | - |
| hybrid-smoke | keyword | 8 | hybrid | 10 | 100 | 0.4000 | 0.9539 | 1.0000 | - |
| hybrid-smoke | meaning | 8 | vector | - | - | - | 1.0000 | 1.0000 | - |
| hybrid-smoke | meaning | 8 | keyword | - | - | - | 0.4572 | 0.6250 | - |
| hybrid-smoke | meaning | 8 | hybrid | 10 | 100 | 0.4000 | 1.0000 | 1.0000 | - |
| hybrid-smoke | mixed | 8 | vector | - | - | - | 1.0000 | 1.0000 | - |
| hybrid-smoke | mixed | 8 | keyword | - | - | - | 0.9516 | 0.9375 | - |
| hybrid-smoke | mixed | 8 | hybrid | 10 | 100 | 0.4000 | 0.9813 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 100 | 1.0000 | 0.9345 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 200 | 1.0000 | 0.9345 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 400 | 1.0000 | 0.9345 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 30 | 100 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 30 | 200 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 30 | 400 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 100 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 200 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 400 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 100 | 100 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 100 | 200 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 100 | 400 | 1.0000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 100 | 0.2000 | 0.9795 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 100 | 0.4000 | 0.9784 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 100 | 0.6000 | 0.9375 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 10 | 100 | 0.8000 | 0.9362 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 100 | 0.2000 | 0.9528 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 100 | 0.4000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 100 | 0.6000 | 0.9213 | 1.0000 | - |
| hybrid-smoke | all | 24 | hybrid | 60 | 100 | 0.8000 | 0.9213 | 1.0000 | - |

## Notes

- Each document is one record: the embedding of 'title text', and the same text for the keyword index. Queries are evaluated with the project's metrics (checked against pytrec_eval, lesson L2).
- hybrid = Reciprocal Rank Fusion of the top candidateK of each list; the final list has 100 results, so candidateK starts at 100. The vector list has weight 1; 'keyword weight' scales the keyword list (Elasticsearch and Qdrant weighted RRF).
- All settings are measured on the test queries, so the best row of each dataset is optimistic. A default must be good on every dataset.
- Vector search is exact, so the numbers measure the query modes, not HNSW recall.

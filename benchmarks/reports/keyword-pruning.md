# Keyword search: common terms left out or kept

Generated: 2026-12-08T07:23:53.677778Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 4096
- jvm_args: [-Xmx4g, --enable-native-access=ALL-UNNAMED]

## Parameters

- result depth: 100
- rounds per query and mode: 3
- tokenizer: FTS5 unicode61, diacritics removed

## Results

| dataset | documents | queries | pruning | nDCG@10 | recall@100 | p50 ms | p95 ms |
|---|---|---|---|---|---|---|---|
| scifact | 5183 | 300 | COMMON_TERMS | 0.6683 | 0.8859 | 1.7895 | 3.7534 |
| scifact | 5183 | 300 | NONE | 0.6683 | 0.8859 | 4.7626 | 11.6188 |
| scifact | 5183 | 300 | v0.3.0 query | 0.6683 | 0.8859 | 5.5184 | 11.8522 |
| nfcorpus | 3633 | 323 | COMMON_TERMS | 0.3072 | 0.2331 | 0.2966 | 1.2490 |
| nfcorpus | 3633 | 323 | NONE | 0.3072 | 0.2331 | 0.3649 | 2.7857 |
| nfcorpus | 3633 | 323 | v0.3.0 query | 0.3072 | 0.2331 | 0.2963 | 3.3271 |
| fiqa | 57638 | 648 | COMMON_TERMS | 0.2342 | 0.5175 | 16.5925 | 37.0157 |
| fiqa | 57638 | 648 | NONE | 0.2342 | 0.5175 | 44.1208 | 83.7515 |
| fiqa | 57638 | 648 | v0.3.0 query | 0.2342 | 0.5175 | 49.3732 | 83.6934 |

## Notes

- COMMON_TERMS leaves out the query terms that are in at least half of the records, when another term stays (FTS5 gives them an IDF of 1e-6). NONE keeps every term. Both run on the same read-only connection, alternating per query; latency is the best of the rounds, so the page cache is warm.
- The term counts are cached per connection until the next commit.

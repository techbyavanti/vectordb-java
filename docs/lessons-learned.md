# Lessons Learned

This file records what the project taught, with the evidence for each lesson. Each lesson has four parts: the situation, the action, the result, and the skill it shows. A new phase adds a new section.

## Skills summary

| Skill area | Evidence in this project |
|---|---|
| Relevance evaluation | Ranking metrics that match `pytrec_eval` on all 300 SciFact queries (L2) |
| ANN benchmarking | Tie-aware recall after a root-cause analysis of SIFT misses (L3) |
| Performance engineering | Exact-search baselines that set the ANN target (L1, L6) |
| Search system design | Storage, index, filter, and hybrid-fusion decisions with costs and alternatives (L8) |
| Engineering judgment | Research of open-source tools before building, LTS choice, zero-warning build (L7, L9) |
| Reproducibility | Pinned toolchains, recorded environments, scripted datasets (L5, L6) |

## Phase 0: Foundations

### L1. Measure the baseline before you build the index

- **Situation:** The plan targets an approximate (HNSW) index. Without an exact baseline, "fast" and "accurate" have no reference.
- **Action:** Before any ANN code, I measured exact search on synthetic Gaussian data, SIFT-1M, and GloVe-1.2M. One thread, k = 10, 200 warm-up queries, 1,000 measured queries, with p50, p95, p99, and QPS.
- **Result:** SIFT-1M exact p50 is 38.1 ms. The Phase 2 target is now a number: recall@10 of at least 0.95 at p50 below 3.8 ms (10 times faster). The exact results are also the recall oracle for every later index.
- **Skill shown:** A target that you cannot measure is not a target. Every optimization starts with a baseline and an oracle.

### L2. Verify the metric code before you trust a metric

- **Situation:** A relevance number is only as correct as the code that computes it. Small rule differences change nDCG and MRR: tie order, rank cut-offs, gain functions, and which queries go into the mean.
- **Action:** I implemented nDCG@10, reciprocal rank, MRR@10, and recall@100 with `trec_eval` rules: ties sorted by score descending, then document ID descending; linear gain; `log2(rank + 1)` discount; mean over queries that are in both the run and the qrels. Then I compared every per-query value with `pytrec_eval` on a BM25 run over BEIR SciFact.
- **Result:** All 300 queries match. The largest difference is 8.33e-17 (floating-point rounding). The BM25 nDCG@10 of 0.687 is near the published 0.665, so the run is also sane. I kept two checks separate: the metric match is the pass/fail test, and the published number is only a sanity check, because the tokenizers differ.
- **Skill shown:** Know the evaluation tool's exact rules, test against the reference implementation, and do not mix "the metric is correct" with "the ranker is good".

### L3. Investigate a surprising result. Do not explain it away

- **Situation:** Exact search must give recall 1.0 against its own ground truth. On SIFT-1M it gave 0.9989.
- **Action:** My first hypothesis was float32 precision loss in the L2 distance. I tested it and did not accept it without evidence. I examined all 11 misses one by one.
- **Result:** The hypothesis was wrong. Every miss was an exact tie at rank 10 (distance difference 0.0), because SIFT contains duplicate vectors. The search was correct; ID-only recall penalized a valid tie order. I added tie-aware recall with the ann-benchmarks rule (a result counts when its distance is at most the true k-th distance plus 1e-3). Recall is now 1.0 on all three datasets, and ADR-0004 uses tie-aware recall for the Phase 2 target.
- **Skill shown:** Root-cause analysis with data. A metric defect can hide as an engine defect, and the reverse. Use the community's standard definition so the numbers compare with published benchmarks.

### L4. Ground truth is valid only for the data it was computed on

- **Situation:** For fast local runs, the benchmark loads only part of a large base set. The published ground-truth file refers to the full base set.
- **Action:** The dataset loader sets the ground truth to "absent" when the base set is truncated. The benchmark then computes its own exact ground truth in double precision. NullAway forces every caller to handle the absent case.
- **Result:** A truncated run cannot report recall against neighbors that are not in the index.
- **Skill shown:** Evaluation data has preconditions. Encode them in types so that a wrong comparison cannot compile.

### L5. Make the toolchain reproducible

- **Situation:** The Python evaluation tools (`h5py`, `pytrec_eval`) failed to build on the system Python 3.14.
- **Action:** A `uv` virtual environment pins Python 3.12 and the package versions. Scripts download and convert the datasets (`scripts/datasets/fetch.sh`).
- **Result:** One command sets up the tools, and the same versions run on every machine.
- **Skill shown:** Pin the evaluation environment. A relevance number that another engineer cannot reproduce has little value.

### L6. Record the environment with every number

- **Situation:** The development machine runs JDK 26, and the project targets JDK 25. Latency depends on JDK, CPU, and memory.
- **Action:** Each report stores the JDK, OS, CPU, and settings next to the results. CI on JDK 25 confirms the build and the tests, and the plan states that CI does not confirm latency.
- **Result:** Every number in `benchmarks/reports/` tells how it was produced.
- **Skill shown:** Honest benchmark reporting: state the conditions and the limits of each claim.

### L7. Research before you build

- **Situation:** The project needed code standards and static analysis that many engineers trust.
- **Action:** I compared formatters, static analyzers, null-safety tools, and architecture-test tools by adoption and fit. Repositories named "best practices" were small and personal, so I did not use them as sources.
- **Result:** Google Java Style (google-java-format), Error Prone, NullAway with JSpecify, ArchUnit, Maven Enforcer, and JaCoCo. The build has zero warnings, and an ArchUnit test keeps the core free of runtime dependencies. ADR-0008 records the comparison.
- **Skill shown:** Choose tools from evidence and record why. The same rule applies to search features: study Lucene, hnswlib, FAISS, and RocksDB before writing an index or a storage engine.

### L8. Make design decisions with costs, not preferences

- **Situation:** A staff review of the first plan found 10 gaps (G1 to G10), for example durability on crash, filter performance, and hybrid-score fusion.
- **Action:** I wrote 13 proposals (P1 to P13) and recorded each accepted decision in an ADR with its alternatives. Examples:
  - **Durability:** a write-ahead log with checksums and sequence numbers, and a SQLite manifest as the single commit point. Replay is idempotent.
  - **Index build cost:** HNSW graphs are built only at compaction. Segments below 20,000 rows are searched exactly, because a graph costs more than it saves at that size.
  - **Filtered search:** the engine selects exact search, in-graph filtering, or post-filtering from the filter selectivity. Phase 2 measures the thresholds.
  - **Hybrid search:** Reciprocal Rank Fusion (k = 60) combines BM25 and vector results, because BM25 scores and vector distances are on different scales.
  - **Quantization:** int8 with per-dimension ranges from the 0.1% and 99.9% quantiles, with float32 kept for rerank.
- **Result:** Every phase has acceptance criteria that a benchmark can check. These are decisions; Phases 1 and 2 will measure them and add the results here.
- **Skill shown:** Search architecture is a set of trade-offs between recall, latency, memory, and durability. State each trade-off and the measurement that will confirm it.

### L9. Choose infrastructure for its lifetime

- **Situation:** Java 27 was the newest release, but it is not a long-term-support release.
- **Action:** The project targets Java 25 (LTS). It does not use the incubator Vector API until that API is final.
- **Result:** A stable platform for long-lived storage code.
- **Skill shown:** A database outlives its first release. Choose dependencies for the support window, not only for new features.

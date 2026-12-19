# Lessons Learned

This file records what the project taught, with the evidence for each lesson. Each lesson uses the STARR format:

- **Situation:** the context and the problem.
- **Task:** what had to be achieved, and the constraint.
- **Action:** what I did, and why.
- **Result:** the measured outcome.
- **Reflection:** the skill it shows, and what I would do again or differently.

A new phase adds a new section.

## Skills summary

| Skill area | Evidence in this project |
|---|---|
| Relevance evaluation | Ranking metrics that match `pytrec_eval` on all 300 SciFact queries; search quality over HTTP measured on every judged query, not on one example (L2, L32) |
| ANN benchmarking | Tie-aware recall after a root-cause analysis of SIFT misses (L3, L4) |
| Performance engineering | Exact-search baselines that set the ANN target; JMH proof that mapped segments scan as fast as heap arrays; an honest int8 latency result with its root cause; cold reads measured without root through `msync` and `mincore`; a false regression traced to machine load; HNSW 11 to 17 times faster than exact at recall 0.96 to 0.996; a sampling bug found by a structured benchmark; keyword search 2.98 times faster after reading the query plan; a size threshold measured again after its cost moved; int8 and SIMD scan kernels with per-query work moved out of the loop; load changes inside one benchmark run found with several forks; a strategy gap traced to the benchmark loop, not the code (L1, L6, L13, L17, L20, L22, L27, L28, L29, L30, L35) |
| Search system design | Storage, index, filter, and hybrid-fusion decisions with costs and alternatives; a metadata index whose thresholds were measured, not guessed; graph and clustering indexes compared on three datasets; product quantization measured against int8; the database measured against NumPy and FAISS (L8, L33, L36, L37, L38) |
| Engineering judgment | Research of open-source tools before building, LTS choice, zero-warning build (L7, L9, L10) |
| Storage and durability | WAL frame design from LevelDB, RocksDB, and Lucene, with exhaustive crash tests; write-order invariant between WAL and SQLite; recovery traced end to end, with fault-injection crash tests; tests checked by mutation; snapshot-based concurrent search; durability modes from Elasticsearch and PostgreSQL, and a macOS power-loss gap found by measuring the sync calls; a review that found a silent-loss path in point-in-time recovery; a reopen bug found by a test that reopened more often (L11, L12, L14, L15, L16, L18, L19, L21) |
| Service engineering and concurrency | An error handler that hid errors; a lock found by a load test; a merge rule that was safe under the writer lock and wrong without it (L24, L25, L26) |
| Product testing | A web UI checked in a real browser as a user does, which found a request no test covered; the same check in CI, proved by a mutation that showed the test tool could not see the request at first (L31, L34) |
| Reproducibility | Pinned toolchains, recorded environments, scripted datasets (L5, L6) |

## Phase 0: Foundations

### L1. Measure the baseline before you build the index

- **Situation:** The plan targets an approximate (HNSW) index. Without an exact baseline, "fast" and "accurate" have no reference.
- **Task:** Set a numeric latency and recall target for Phase 2, and an oracle to measure recall against.
- **Action:** Before any ANN code, I measured exact search on synthetic Gaussian data, SIFT-1M, and GloVe-1.2M. One thread, k = 10, 200 warm-up queries, 1,000 measured queries, with p50, p95, p99, and QPS.
- **Result:** SIFT-1M exact p50 is 38.1 ms. The Phase 2 target is now a number: recall@10 of at least 0.95 at p50 below 3.8 ms (10 times faster). The exact results are also the recall oracle for every later index.
- **Reflection:** A target that you cannot measure is not a target. Every optimization starts with a baseline and an oracle. I would do this first again on any search project.

### L2. Verify the metric code before you trust a metric

- **Situation:** A relevance number is only as correct as the code that computes it. Small rule differences change nDCG and MRR: tie order, rank cut-offs, gain functions, and which queries go into the mean.
- **Task:** Prove that the Java metrics give the same values as the standard tool, before any ranking result depends on them.
- **Action:** I implemented nDCG@10, reciprocal rank, MRR@10, and recall@100 with `trec_eval` rules: ties sorted by score descending, then document ID descending; linear gain; `log2(rank + 1)` discount; mean over queries that are in both the run and the qrels. Then I compared every per-query value with `pytrec_eval` on a BM25 run over BEIR SciFact.
- **Result:** All 300 queries match. The largest difference is 8.33e-17 (floating-point rounding). The BM25 nDCG@10 of 0.687 is near the published 0.665, so the run is also sane.
- **Reflection:** Know the evaluation tool's exact rules and test against the reference implementation. I kept two checks separate: the metric match is the pass/fail test, and the published number is only a sanity check, because the tokenizers differ. Do not mix "the metric is correct" with "the ranker is good".

### L3. Investigate a surprising result. Do not explain it away

- **Situation:** Exact search must give recall 1.0 against its own ground truth. On SIFT-1M it gave 0.9989.
- **Task:** Find whether the search, the ground truth, or the metric was wrong.
- **Action:** My first hypothesis was float32 precision loss in the L2 distance. I did not accept it without evidence, and examined all 11 misses one by one.
- **Result:** The hypothesis was wrong. Every miss was an exact tie at rank 10 (distance difference 0.0), because SIFT contains duplicate vectors. The search was correct; ID-only recall penalized a valid tie order. I added tie-aware recall with the ann-benchmarks rule (a result counts when its distance is at most the true k-th distance plus 1e-3). Recall is now 1.0 on all three datasets, and ADR-0004 uses tie-aware recall for the Phase 2 target.
- **Reflection:** Root-cause analysis with data, not with the first plausible story. A metric defect can hide as an engine defect, and the reverse. Use the community's standard definition so the numbers compare with published benchmarks.

### L4. Ground truth is valid only for the data it was computed on

- **Situation:** For fast local runs, the benchmark loads only part of a large base set. The published ground-truth file refers to the full base set.
- **Task:** Prevent any run from reporting recall against neighbors that are not in the index.
- **Action:** The dataset loader sets the ground truth to "absent" when the base set is truncated. The benchmark then computes its own exact ground truth in double precision. NullAway forces every caller to handle the absent case.
- **Result:** A truncated run cannot use the wrong ground truth. The compiler rejects code that ignores the absent case.
- **Reflection:** Evaluation data has preconditions. Encode them in types so that a wrong comparison cannot compile, instead of relying on a comment or on memory.

### L5. Make the toolchain reproducible

- **Situation:** The Python evaluation tools (`h5py`, `pytrec_eval`) failed to build on the system Python 3.14.
- **Task:** Give every engineer and machine the same working evaluation tools with one command.
- **Action:** A `uv` virtual environment pins Python 3.12 and the package versions. Scripts download and convert the datasets (`scripts/datasets/fetch.sh`).
- **Result:** One command sets up the tools, and the same versions run on every machine.
- **Reflection:** Pin the evaluation environment. A relevance number that another engineer cannot reproduce has little value.

### L6. Record the environment with every number

- **Situation:** The development machine runs JDK 26, and the project targets JDK 25. Latency depends on JDK, CPU, and memory.
- **Task:** Make every benchmark number traceable to the conditions that produced it.
- **Action:** Each report stores the JDK, OS, CPU, and settings next to the results. CI on JDK 25 confirms the build and the tests, and the plan states that CI does not confirm latency.
- **Result:** Every number in `benchmarks/reports/` tells how it was produced.
- **Reflection:** Honest benchmark reporting states the conditions and the limits of each claim.

### L7. Research before you build

- **Situation:** The project needed code standards and static analysis that many engineers trust.
- **Task:** Choose tools from evidence of wide use, not from personal preference or small "best practices" lists.
- **Action:** I compared formatters, static analyzers, null-safety tools, and architecture-test tools by adoption and fit. Repositories named "best practices" were small and personal, so I did not use them as sources.
- **Result:** Google Java Style (google-java-format), Error Prone, NullAway with JSpecify, ArchUnit, Maven Enforcer, and JaCoCo. An ArchUnit test keeps the core code free of non-JDK imports. ADR-0008 records the comparison.
- **Reflection:** Choose tools from evidence and record why. The same rule applies to search features: study Lucene, hnswlib, FAISS, and RocksDB before writing an index or a storage engine.

### L8. Make design decisions with costs, not preferences

- **Situation:** A staff review of the first plan found 10 gaps (G1 to G10), for example durability on crash, filter performance, and hybrid-score fusion.
- **Task:** Close each gap with a decision that states its cost and the measurement that will confirm it.
- **Action:** I wrote 13 proposals (P1 to P13) and recorded each accepted decision in an ADR with its alternatives. Examples:
  - **Durability:** a write-ahead log with checksums and sequence numbers, and a SQLite manifest as the single commit point. Replay is idempotent.
  - **Index build cost:** HNSW graphs are built only at compaction. Segments below 20,000 rows are searched exactly, because a graph costs more than it saves at that size.
  - **Filtered search:** the engine selects exact search, in-graph filtering, or post-filtering from the filter selectivity. Phase 2 measures the thresholds.
  - **Hybrid search:** Reciprocal Rank Fusion (k = 60) combines BM25 and vector results, because BM25 scores and vector distances are on different scales.
  - **Quantization:** int8 with per-dimension ranges from the 0.1% and 99.9% quantiles, with float32 kept for rerank.
- **Result:** Every phase has acceptance criteria that a benchmark can check. These are decisions; Phases 1 and 2 will measure them and add the results here.
- **Reflection:** Search architecture is a set of trade-offs between recall, latency, memory, and durability. State each trade-off and the measurement that will confirm it, so that data can overturn a decision.

### L9. Choose infrastructure for its lifetime

- **Situation:** Java 27 was the newest release, but it is not a long-term-support release.
- **Task:** Choose a Java version for long-lived storage code.
- **Action:** The project targets Java 25 (LTS). It does not use the incubator Vector API until that API is final.
- **Result:** A stable platform with a long support window.
- **Reflection:** A database outlives its first release. Choose dependencies for the support window, not only for new features.

### L10. A quality gate that only reports is not a gate

- **Situation:** Phase 0 reported "zero warnings". In Phase 1, a full build showed an Error Prone warning in `VectorRecord` that was already in the Phase 0 code.
- **Task:** Find why the check missed the warning, and make sure no warning can pass again.
- **Action:** I found the cause: the Phase 0 check used `mvn -q`, which hides warnings. I fixed the warning, set `failOnWarning` in the compiler plugin, and corrected the earlier claim in the report.
- **Result:** Any compiler, Error Prone, or NullAway warning now fails the build, locally and in CI. The rule no longer depends on how a person reads the log.
- **Reflection:** When a check fails in silence, fix the mechanism, not only the symptom, and report the earlier wrong claim openly. Next time, I would make the gate fail the build from the first day.

## Phase 1: Storage engine

### L11. Copy proven designs, and know where yours differs

- **Situation:** The write-ahead log must keep every acknowledged write through a crash. It must also tell a torn last write (safe to drop) from corruption (not safe to drop).
- **Task:** Design a WAL format and replay rule that never drops an acknowledged write in silence.
- **Action:** I read the LevelDB and RocksDB log formats and the Lucene commit, live-docs, and file-deletion code before writing the WAL. I took one WAL file per memtable (deleted after flush, never truncated), the directory sync before a commit, and Lucene's checksummed file footers. I found one gap: when the checksum does not cover the length, a corrupt length in a middle frame can look like a torn tail, and replay then drops later acknowledged writes in silence. LevelDB limits this with 32 KB blocks. I gave the frame header its own CRC32C instead.
- **Result:** Two exhaustive tests prove the replay rule. One cuts the file at every byte offset: replay always returns exactly the complete frames. One flips each byte of the file: a change before the last frame always stops the open, and is never dropped in silence. A separate test proves that a corrupt middle-frame length is detected.
- **Reflection:** Read the source of systems that have run in production for years, adopt their failure handling, and test the failure modes exhaustively, not by example. Know exactly where your design differs from theirs, and why.

### L12. Two durable stores need one ordering rule

- **Situation:** A write goes to two durable stores: the WAL and the SQLite records table. The plan said "write SQLite after the WAL append". In "per interval" durability mode, the WAL append reaches the disk only at the next `force`, but a SQLite commit reaches the disk at once.
- **Task:** Keep the two stores consistent through a crash at any point, in both durability modes.
- **Action:** I traced a crash in that window. SQLite keeps a new version of a record, the WAL loses it, and the old version in a flushed segment no longer has a matching row. I changed the rule to an invariant: the records table is never ahead of the durable WAL. Batches are written to SQLite only after the WAL `force` that covers them. I also checked replay with deletes: an upsert applies only above the stored sequence number, a delete only removes older versions, and a test replays every crash prefix.
- **Result:** The invariant holds in both durability modes. Metadata is stored in the same type-preserving binary form as the WAL, because JSON would change `Integer` to `Long` after recovery and change filter results.
- **Reflection:** Reason about crash windows between stores, not only within one store, and state the rule as an invariant that code and tests can check. I found this at design time, before the code, which is the cheapest time to find it.

### L13. Measure the cost of an abstraction before you build on it

- **Situation:** Segments are memory-mapped files, read through the Foreign Function and Memory API (`MemorySegment`), as Lucene does. Every exact search scans them in place. The earlier code scanned a heap `float[]`.
- **Task:** Make sure that the move from heap arrays to mapped files does not slow down search, before the engine depends on it.
- **Action:** I read Lucene's `CodecUtil` (file header and checksum footer) and its flat vector format (vector data aligned at 4096 bytes), and used both. I chose `MemorySegment` over `MappedByteBuffer`: it has no 2 GiB limit, so the plan's chunked mapping was no longer needed. Then I wrote a JMH benchmark that runs the same dot-product loop over a heap array and over the mapped segment.
- **Result:** 3.01 ms against 3.07 ms for 100,000 vectors of 128 dimensions, and 31.3 ms against 32.2 ms at 768 dimensions: no measurable cost. The result is in `benchmarks/reports/segment-scan.md`. Tests also prove that every changed byte in a segment file is detected at open, and that a read after close fails safely instead of reading freed memory.
- **Reflection:** A storage abstraction can quietly cost a factor in the hot loop. Measure it with the real loop before building on it. The page cache was warm in this test; a cold-read test belongs to the Phase 1 benchmark.

### L14. Trace recovery before you fix the schema

- **Situation:** The records table cleared a record's location on upsert and removed the row on delete. This was simple, and every records-table test passed.
- **Task:** Join the WAL, the records table, the segments, and the manifest into one durable collection that recovers after a crash.
- **Action:** Before I wrote the collection, I traced a crash after an update of a flushed ID: the WAL frame and the records-table row are durable, and the tombstone for the old segment row is not yet committed. Recovery then had no way to find that segment row, so the old version would come back in search. I changed the schema: each row keeps the location and sequence number of its newest flushed version (`seg_seq`), and a deleted ID keeps a marked row until its tombstone commits. A pending tombstone is then any row with `seg_seq < seq`, which one SQL query rebuilds. I also added a fault-injection hook at the four crash points that ADR-0001 names, and a test for each.
- **Result:** All four crash tests pass: after a crash at each point, a reopen returns every acknowledged write, no deleted or replaced version comes back, and no left-over file stays. A random test with three metrics, many flushes, updates of flushed IDs, and deletes gives the same top-10 results as brute force, before and after a reopen. 76 core tests pass.
- **Reflection:** Unit tests of each part could not find this gap. Only a trace of the whole recovery path did. For each piece of state that only memory holds, ask how recovery rebuilds it.

### L15. Prove that a new test can fail

- **Situation:** Compaction copies rows that have a pending tombstone, and then rebuilds the pending tombstones from the records table. Without the rebuild, an old version of a record would come back in search after a compaction.
- **Task:** Make sure that the tests detect this fault, and do not only pass.
- **Action:** I wrote a test that compacts while the memtable holds a newer version of a copied row, and compares search results with brute force. Then I removed the rebuild call for one run, as a manual mutation test.
- **Result:** With the call removed, the new test failed. With the call in place, all 85 core tests pass.
- **Reflection:** A test that was never seen to fail proves little. For each fix of a correctness rule, remove the fix once and watch the test fail.

### L16. Publish state that must agree in one step

- **Situation:** A search reads two things: the memtable, which holds the new version of an updated ID, and the pending tombstones, which hide the old version in a segment. A writer changes both.
- **Task:** Let searches run during writes, flushes, and compactions without the writer lock, and never show an ID twice.
- **Action:** I made the segment state an immutable snapshot (segment list, deleted rows, pending tombstones). A writer changes the memtable and publishes the new snapshot under one write lock; a search scores the memtable and takes the snapshot under the read lock, then scores the segments without a lock. Mapped segments are reference-counted, so a compaction unmaps an input only after the last search that uses it ends. For the test, each ID keeps one fixed vector, so a query with that vector puts every visible version of the ID at the top, and a stale version shows as a duplicate.
- **Result:** Four reader threads searched during 300 write batches with many flushes and compactions, and saw no duplicate and no error. When I unmapped compacted segments at once (a mutation), two of the three concurrency tests failed with "Already closed". 88 core tests pass.
- **Reflection:** Two pieces of state that must agree for a reader must also change together for that reader. Design the test so that the race, if it exists, gives a visible wrong answer.

### L17. A smaller format is not a faster scan until you measure it

- **Situation:** ADR-0005 expected int8 codes to make search faster, because a scan reads 4 times fewer bytes.
- **Task:** Build int8 storage with float32 rerank, and check recall and latency on real data.
- **Action:** I compared Lucene, FAISS, and Qdrant, and chose per-dimension ranges (FAISS), a fixed-seed sample of 25,000 rows (Lucene), and rescoring with oversampling (Qdrant). I folded the decode into the query, so each row costs one dot product with its codes. I measured SIFT and GloVe (200,000 rows) with oversample 0 to 8, and then the scan loops alone with JMH. I also tried two loop changes and measured each.
- **Result:** Recall met the target: 0.9999 (SIFT) and 0.999 (GloVe) with oversample 4, against 0.9894 and 0.9702 without rerank. Scan data was 4 times smaller. But p50 latency was 28% to 37% higher than float32. JMH showed that the int8 loop itself is 12% to 27% slower: with the data in memory, the scan is limited by computation, and each byte is converted to a float. Both loop changes were slower too (4.37 and 4.30 ms against 3.93 ms).
- **Reflection:** A format that reads fewer bytes helps only when bytes are the bottleneck. I recorded the result as it is, kept the simplest loop, and wrote down the next step (integer dot products or the Vector API) instead of claiming a speed-up. The cold-read test will show where int8 helps.

### L18. Measure what a sync call costs before you trust it

- **Situation:** The write-throughput benchmark showed 4 ms per write with durability "per request". Each write had two syncs: the WAL `force` and the SQLite commit (`synchronous=FULL`).
- **Task:** Find where the 4 ms goes, and make "per interval" durability cheaper.
- **Action:** I timed each sync alone. A `FileChannel.force` cost 3.8 ms. Switching SQLite to `synchronous=NORMAL` saved only 0.02 ms per write, so the SQLite commit did almost no work. I read the sources: since JDK 9, `force` on macOS uses `F_FULLFSYNC`, which flushes the drive cache (JDK-8080589), but SQLite uses a plain `fsync` unless `PRAGMA fullfsync=ON`. So a manifest commit was not safe from a power loss, while the old WAL files were deleted after it. I set `fullfsync=ON`, kept `synchronous=FULL` only for commit points, and used `NORMAL` for records-table batches, which the WAL replays. A test checks the pragmas after each kind of commit.
- **Result:** A commit point now costs 4.0 ms (a real flush), a records-table batch 0.13 ms. Per-request throughput did not change (258 records/s at batch size 1), so the fix costs nothing. "Per interval" writes reached about 95,000 records/s.
- **Reflection:** A sync that is too fast is a warning, not good news. I found the gap only because I broke one number into its parts. Next time I will measure each durability primitive on the target platform at the start, and write down what it really flushes.

### L19. A recovery mode that accepts loss needs a check for what it must not lose

- **Situation:** Point-in-time replay (L18's "per interval" mode) stops at the first bad frame of the newest WAL file and drops the rest. All my tests passed.
- **Task:** Review all uncommitted changes for correctness before I closed Phase 1.
- **Action:** A code review of the diff listed 10 issues. The most serious: point-in-time replay accepted *any* bad frame, also a frame that was forced and already written to the records table. Bit rot in such a frame would drop acknowledged writes in silence, leave records-table rows with no vector, and reuse their sequence numbers. I added one check: after replay, the highest sequence number in the records table must not be above the last replayed one, else the open fails. I fixed the other nine (among them an int overflow of `k * oversample`, early flushes in "per interval" mode, a file leak in `close`, and old collections that no longer opened), added a test for each behavior change, and confirmed with mutations that the new tests fail without the fixes.
- **Result:** 109 core tests pass. A corrupt drained frame now fails the open with a clear message, and a lost unforced frame still recovers to a clean prefix.
- **Reflection:** When a recovery rule tolerates loss, I must also state what it must never lose, and check that with an invariant that a second source of truth can confirm. My tests proved the tolerant path; they did not try to break it. A review of the whole diff found what tests written next to the code did not.

### L20. Compare benchmarks only within one run

- **Situation:** The Phase 1 report compared durable search with the Phase 0 numbers of 2026-12-04. Durable float32 looked 1.8 times slower on SIFT-1M (68.3 against 38.1 ms).
- **Task:** Find the cause before I record a regression or start to optimize.
- **Action:** I ran the scan loops alone with JMH at 1,000,000 rows: a heap array took 63.4 ms and the mapped segment 60.5 ms, so mapping was not the cause. Then I ran the unchanged Phase 0 code again: 71.3 ms, not 38.1. The process list showed a virtual machine at about half a CPU and 11.9 GB of swap in use. An exact scan is limited by memory bandwidth, so other load slows it. I changed the Phase 1 report to measure Phase 0 in the same run, and made the Phase 2 target relative to exact search in the same run.
- **Result:** In one run, durable float32 is 0.95 times the in-memory p50 on SIFT-1M (68.2 against 71.5 ms) and 0.94 times on GloVe. There was no regression.
- **Reflection:** A stored baseline is valid only for the machine state it was measured in. I almost optimized code that was not slow. Now each comparison runs both sides in one process, one after the other, and each report records the conditions it ran under.

## Phase 2: Approximate and hybrid search

### L21. A test that does a normal thing more often finds old bugs

- **Situation:** Phase 1 was done, with 109 tests and crash tests at six points. In Phase 2, a new HNSW test opened the same collection six times in a row, once for each filter strategy.
- **Task:** Make the new test pass.
- **Action:** The test failed with `FileAlreadyExistsException` for a WAL file. I traced it: each open creates a new, empty WAL file named after the next sequence number. With unflushed writes, recovery kept that empty file, because its "last sequence" was taken from the file before it. So the third open without writes tried to create the same file name again. I wrote a regression test that opens a collection with unflushed data five times, saw it fail, and then made recovery delete WAL files that have no frames.
- **Result:** The regression test and all 132 core tests pass. The bug had been in the code since the first recovery code; no Phase 1 test opened a collection more than twice without writes.
- **Reflection:** Crash tests check the unusual paths, but this bug was on an ordinary path repeated. I will add "repeat the normal operation N times" cases (open, close, flush) to the tests of each stateful component.

### L22. A fixed-stride sample can alias with the data

- **Situation:** Filtered search chooses a strategy per segment from the filter selectivity, estimated on a sample of 256 rows. I first sampled every `rows / 256`-th row.
- **Task:** Measure the strategies on SIFT-1M at 1% to 90% selectivity and set the AUTO rule (exact below 3%, in-graph above).
- **Action:** The benchmark showed AUTO at 1% taking 123 ms, the cost of in-graph filtering, while exact took 72 ms. The 640,000-row segment had a stride of 2,500, a multiple of 100, and the benchmark metadata was `bucket = row % 100` in write order. So every sampled row had the same bucket, and the estimate was 0% or 100%, never 1%. I replaced the stride with 256 rows drawn at random, with the segment ID as the seed so that a query is repeatable, added a test on periodic rows, and measured again.
- **Result:** AUTO at 1% took 72.6 ms (exact) and followed the faster strategy at every measured selectivity. The corrected estimates also changed post-filtering from slow to the lowest p50, which showed that its first numbers were wrong for the same reason.
- **Reflection:** Real data is often ordered (by time, by ID, by tenant), so a fixed stride is a correlated sample. A benchmark with a known, structured distribution found the bug; random synthetic metadata would have hidden it. I now use seeded random samples for every estimate.

### L23. A standard default is a starting point, not a result

- **Situation:** Hybrid search used Reciprocal Rank Fusion with `k = 60` and equal weights, the constant of Cormack et al. and the Elasticsearch default. ADR-0006 said that the BEIR results decide.
- **Task:** Measure vector, keyword (BM25), and hybrid search on BEIR SciFact, NFCorpus, and FiQA with BGE-base embeddings, and choose the fusion defaults.
- **Action:** I first checked the single modes against published BEIR numbers (BM25 on FiQA: 0.234 here, 0.236 published). Equal-weight RRF was worse than vector search alone on all three sets, by 0.006 to 0.052 nDCG@10. I added list weights, as in Elasticsearch and Qdrant, and swept the keyword weight. To limit overfitting to the test queries, I checked that a choice made on any two datasets is also good on the third.
- **Result:** RRF `k = 10` with keyword weight 0.4 was better than vector search alone on all three sets (+0.001 to +0.014). Each two-dataset choice selected 0.4, which was also the best value, or within 0.0003 of it, on the third set. It became the default.
- **Reflection:** Equal weights assume that both lists are equally good. A strong embedding model breaks that assumption, and the best weight depends on the model. A default from another system needs a measurement on this system before I keep it. The gain is small, so the measurement also showed that hybrid search is mostly for exact-term queries, not for general relevance.

## Phase 3: Service and release

### L24. An error handler that throws hides the error it handles

- **Situation:** The service maps every error to RFC 9457 Problem Details with a `code` field, in one `@RestControllerAdvice` (ADR-0009).
- **Task:** Make validation errors return `validation_failed` with a list of the invalid fields.
- **Action:** The end-to-end test got status 400 with an empty body and no content type. The handler set the problem properties with `Map.of(...)` and then added the field list with `setProperty`, which threw `UnsupportedOperationException` on the immutable map. Spring then fell back to its default resolver, which sends a bare 400. I changed the handler to set each property with `setProperty`. Two more fixes came from the same test: without `-parameters`, path variables had no names (and the class files were rebuilt only by a clean build), and `@Validated` on a controller made Spring throw `ConstraintViolationException` instead of the MVC exception that the handler maps.
- **Result:** All 16 error codes return Problem Details with their `code`. The tests check the status and the code of each one, and the content type of every client error.
- **Reflection:** A wrong status code is easy to see, but a correct status with the wrong body is not. The tests check the content type and the `code` field, not only the status, and that check found all three problems.

### L25. A load test finds the lock that a unit test cannot

- **Situation:** Keyword search ran on the writer's SQLite connection and took the writer lock (ADR-0006). The in-process benchmarks ran one query at a time, so the lock never showed.
- **Task:** Measure the HTTP service with 1 to 64 clients on BEIR FiQA (plan Phase 3 item 8).
- **Action:** A short trial run showed vector search scaling from 24.8 to 200 QPS with 8 clients, but keyword search falling from 8.5 to 7.0 QPS and hybrid search staying at about 7 QPS. Every keyword search waited for the one lock. I read Chroma's SQLite pool (one read connection per thread), and added a bounded pool of read-only connections instead, because per-thread connections are not bounded with virtual threads. A new test runs four keyword-search threads during 400 upserts.
- **Result:** Keyword search reached 51.2 QPS at 16 clients and hybrid search 44.5 QPS, about 7 times more than before. I also tested an FTS5 `optimize`; it did not change the single-query time (77.8 against 78.7 ms), because a common query matches almost all documents.
- **Reflection:** A lock is correct at any load and slow only under concurrency, so only a concurrent measurement shows its cost. The load test belongs to the plan of every service, and a "known limitation" in an ADR should get a measurement before it is accepted.

## Phase 4: Performance

### L26. A rule that is safe under a lock can be wrong without it

- **Situation:** Phase 4 moved the slow part of a compaction (copy, graph build, file write) out of the writer lock (ADR-0001 decision 10). The merge commit reused the flush rule for record locations: move a record unless its stored version is newer than the copied row, or it has no location.
- **Task:** Show that background merges keep every record correct, and that the build passes everywhere.
- **Action:** All tests passed on macOS, and the stress test passed 25 times in a row. In the Linux container (`scripts/run.sh test --docker`), the stress test failed once: a merge commit stopped with "records still point to removed segment 44". I worked out the sequence: during a merge, a record was deleted, a flush purged its records-table row, and the record was written again, so its row had no location. The commit's rule accepted "no location" and bound the record to its old row, which the same commit marked as deleted; the next merge of that segment then found the record pointing to a row it did not copy. Under the writer lock this sequence cannot happen between plan and commit. I changed the merge commit to move a record only from the exact input row it copied, added a test that pauses a merge and runs the sequence, and checked that the test fails with the old rule.
- **Result:** 146 core tests pass on macOS and in Linux; the stress tests passed 10 more times in the container. The manifest's own check had stopped the bad commit, so no data was lost even before the fix.
- **Reflection:** When code leaves a lock, every rule that it inherited must be checked again for the states that the lock used to exclude. Running the tests on a second platform found a timing that the first one never produced, and a safety check at the commit turned a silent error into a stop.

### L27. Read the query plan, not only the query

- **Situation:** Keyword search sorted the FTS5 matches with `ORDER BY bm25(records_fts)` and joined each match with the records table for its ID and metadata.
- **Task:** Make FiQA keyword search at least 2 times faster without a change in nDCG@10 (plan Phase 4 item 2).
- **Action:** I left out query terms that are in at least half of the records, which FTS5 weights with an IDF of 1e-6. On FiQA this gave 1.97 times, just short of the target. I then compared `EXPLAIN QUERY PLAN` for `ORDER BY bm25(records_fts)` and `ORDER BY rank`: the first had `USE TEMP B-TREE FOR ORDER BY`, so SQLite joined every match before it sorted; with `rank`, FTS5 sorts by itself and the join runs only for the rows that are read. Both give the same order.
- **Result:** Together, FiQA keyword search went from 49.4 to 16.6 ms at p50 (2.98 times) against the v0.3.0 query in the same run, with the same nDCG@10 on three datasets.
- **Reflection:** Two SQL forms that mean the same can have different plans. I now check the plan of every hot query, and the report keeps the old query as a baseline, so the gain of each step is visible.

### L28. Retest a threshold when the cost it guarded against moves

- **Situation:** Since Phase 0, segments below 20,000 rows had no HNSW graph, on the assumption that a graph costs more than it saves at that size (see the Phase 0 index notes). Graphs were built inside flushes and merges, so their cost was a write stall.
- **Task:** Remove the latency floor of segments without graphs (plan Phase 4 item 3).
- **Action:** After background compaction moved graph builds off the write path, I let the merge thread also index flushed segments, as Qdrant's optimizer indexes plain segments, and measured `minRows` 20,000, 10,000, and 5,000 with the same code in one run.
- **Result:** At 5,000, SIFT-1M search at recall@10 0.961 took 0.65 ms instead of 1.86 ms, and FiQA-768 (no graphs before) reached 12.9 times faster than exact at recall 0.977. Write time did not change. The default is now 5,000.
- **Reflection:** The 20,000 threshold was right for graphs built under the writer lock, and wrong once they were not. A threshold encodes a cost trade-off; when an earlier change moves the cost, the threshold needs a new measurement.

### L29. Move per-query work out of a vectorized inner loop

- **Situation:** Int8 scans were slower than float32 scans when the data was in memory (ADR-0005), because the loop converted each byte to a float. Plan Phase 4 item 4 required the int8 scan to be faster.
- **Task:** Make the int8 scan faster than the float32 scan on warm data, with unchanged results, after float32 also became faster with the Vector API.
- **Action:** I changed the int8 scan to integer products with an 8-bit query (as Lucene and Qdrant do) and wrote a Vector API kernel. I first timed six kernel shapes in one scratch program, then measured the chosen kernel with JMH against vectorized float32 in the same run.
- **Result:** The first kernel widened the query bytes to shorts in every row. It was not faster than vectorized float32 at 768 dimensions (18.7 ± 4.7 ms against 17.7 ms). With the query widened to shorts once per query (`ByteQuery.shorts`), the same scan took 11.5 ms against 17.8 ms. Two other shapes were slower: four rows at a time with a helper method (101 ms), and bytes widened directly to ints (16.0 ms).
- **Reflection:** In a vectorized loop, each extra conversion costs as much as the useful work. Work that depends only on the query belongs in the per-query preparation, not in the per-row loop. A quick scratch comparison of several shapes, in one run, found this faster than tuning one shape in JMH.

### L30. Load can change during one run: use several forks

- **Situation:** Lesson L20 says to compare numbers only within one run. During Phase 4 item 4, a browser and a virtual machine used several CPU cores while the laptop ran on battery.
- **Task:** Check that the new scalar float32 kernel is not slower than the v0.3.0 loop.
- **Action:** One JMH run measured both, with one fork for each benchmark. The kernel ran first, the v0.3.0 loop later. I then ran both again with three forks each, and read the JIT inlining log.
- **Result:** The first run showed 6.015 ms for the kernel against 3.112 ms for the v0.3.0 loop. The other load had stopped between the two benchmarks: all later benchmarks in that run were about 2 times faster than in the run before it. With three forks, the kernel took 3.072 ± 0.024 ms and the v0.3.0 loop 3.076 ± 0.012 ms, and the log showed the kernel inlined into the scan.
- **Reflection:** A single run is not one moment: benchmarks in one run execute minutes apart. Use several forks, check that the error bars are small, and repeat a surprising result before acting on it.

## Phase 5: Web UI

### L31. Use the UI as a user does before you call it done

- **Situation:** Phase 5 added a web UI. Its logic had 15 unit tests, and a server test checked the `/ui/` path, the redirect, and `/actuator/info`. All passed.
- **Task:** Confirm that the UI works with a real browser, a real service with an API key, and real data.
- **Action:** The built-in browser tools were not available in the session, so I drove the installed Chrome in headless mode with `puppeteer-core`, from a folder outside the project. The script did the full flow: type the key, create a collection, upload BEIR SciFact (51 MB, 5,183 records), search in three modes, "more like this", a bad filter, a record page, the console, and the Service page, in both themes and at phone width. It also logged every failed request.
- **Result:** All steps worked. The log showed one defect that no test covered: the browser asked for `/favicon.ico`, which is behind the API key, and got 401 on every page load. An empty icon in `index.html` fixed it. The same run confirmed that "more like this" returns the clicked record first (score 1.0000).
- **Reflection:** Unit tests check the parts I thought of. A browser also makes requests that nobody wrote, such as the favicon, and only a run as a user shows them. The check is manual for now; a browser test in CI is in the backlog.

### L32. Take examples only from the judged queries

- **Situation:** After the data was loaded, I showed a sample search with the first query of `scifact-queries.jsonl`.
- **Task:** Show that search finds relevant documents.
- **Action:** I printed the query, its relevant documents from `qrels/test.tsv`, and the top 3 results of each mode.
- **Result:** The list of relevant documents was empty. The queries file has 1,109 queries from all splits, and only 300 have judgments in the test split, so query 0 could not show anything. I then measured all 300 judged test queries: P@1 0.623 (vector), 0.543 (keyword), and 0.633 (hybrid). `scripts/eval/http_search_check.py` now skips queries without judgments.
- **Reflection:** One example proves little, and an example without judgments proves nothing. Measure the whole judged set, and choose examples only from it.

## Phase 6: Record browsing, metadata index, and a browser test

### L33. Measure a crossover before you set a threshold for it

- **Situation:** Phase 6 added an in-memory metadata index per segment (ADR-0004 decision 7). With an index answer, a segment scan can score only the matching rows, one row at a time, in place of all rows in blocks. I set a threshold from my expectation: score only the index rows below 20% selectivity, because one-row reads cost more than a block scan. `AUTO` kept its limit of 3% for the exact scan, which Phase 2 measured without an index.
- **Task:** Make a filter that keeps 1% of SIFT-1M at least 5 times faster, with the same results (plan Phase 6 item 2), and set both thresholds from data.
- **Action:** I wrote `MetadataIndexReport`, which runs each filter two ways on one collection, query by query in turn: `Filters.lessThan`, which the index answers, and a lambda with the same result, which it cannot read. I first ran it with the one-row scan for every selectivity, to find where the block scan wins.
- **Result:** The block scan never won: the one-row scan took 20.6 ms against 30.9 ms at 50%, and 31.2 ms against 30.7 ms at 90%. I removed the threshold. The run also showed that the 3% `AUTO` limit was wrong with an index: the exact scan took 4.1 ms at 5% against 16.6 ms for the graph. The final run put the crossover between 15% (scan 8.38 ms, graph 11.0 ms) and 20% (scan 10.4 ms, graph 8.53 ms), and `AUTO` now uses 15% when the index answers. A 1% filter takes 1.32 ms against 35.9 ms without the index (27 times), with the same recall.
- **Reflection:** My expectation about one-row reads was wrong for this data: the rows of a segment are memory-mapped and in the page cache, so a one-row read is cheap. A threshold is a measured crossover; one measurement with the switch forced to one side showed whether a crossover exists before I tuned it. The same change also moved a threshold in another class, as in L28.

### L34. A browser test tool can miss requests that the browser makes outside the page

- **Situation:** Phase 6 item 3 moved the manual browser check of lesson L31 into CI with Playwright. The manual run had found one defect: `/favicon.ico` was behind the API key and got 401. The acceptance says that the CI test must fail on such a defect.
- **Task:** Write a browser test that fails on any failed request, and show that it fails on the real defect.
- **Action:** The test recorded every response with Playwright's `response` event. I removed the empty icon from `index.html`, the fix of L31, and ran the test. Then I wrote a short script that opened the UI without the icon in four browser modes, with Playwright's events and with a Chrome DevTools Protocol (CDP) session side by side.
- **Result:** The test passed with the defect in place. The default headless shell did not request the icon. Full Chromium, Chrome, and Chrome with a window requested it and got 401, but only the CDP network events showed the request; Playwright's events did not show it in any mode. The test now uses full Chromium (`channel: "chromium"`) and records responses through CDP. Without the icon, both tests fail with `401 /favicon.ico`; with the icon, both pass.
- **Reflection:** A green test proves nothing until it has failed once on the defect it is for. The same mutation check as in L15 found here that the tool did not see the requests that the browser makes outside the page. I will run a mutation check for every new kind of test.

## Phase 7: Retrieval trade-offs

### L35. In a benchmark loop, the query before a query changes its latency

- **Situation:** The Phase 6 metadata-index report showed `AUTO` with the index 1.6 times slower than `EXACT` with the index at 5% and 10% selectivity (6.15 against 3.86 ms, and 9.96 against 6.15 ms). Below 15%, both strategies run the same scan of the index rows, so the code could not explain the gap. The report ran the indexed filter and an opaque filter with the same result query by query in turn, to give both the same machine load (L20, L30).
- **Task:** Find the cause before changing `AUTO`, which was Phase 7 item 1.
- **Action:** I added options to the report and ran three tests on SIFT-1M. First, EXACT, AUTO, EXACT, AUTO in one run, to test the order of the strategies. Second, each filter in its own pass of all queries. Third, each filter in its own pass, with each of `EXACT`, `AUTO`, and `IN_GRAPH` run three times, compared by the median p50.
- **Result:** In the first test, both `AUTO` runs were slow (6.33 to 10.21 ms) and both `EXACT` runs were fast (3.69 to 6.13 ms), so the order of the strategies was not the cause. In the second test, the gap was gone (5%: `AUTO` 4.93 against `EXACT` 5.76 ms). The difference was the query in between: with `AUTO`, the opaque filter was a graph search that decodes metadata at each visit; with `EXACT`, it was a full scan. In the third test, `AUTO` was within 7% of the faster strategy at 7 of 8 points. The same scan also ran faster in its own pass: at 1%, 0.51 ms against 1.32 ms in the Phase 6 run. One run against another of the same code differed by up to 22%, so one run per strategy could not show a gap below that.
- **Reflection:** Interleaving gives two variants the same machine load, but each variant then runs after a different kind of query, with a different state of the CPU caches and of the JIT profile. I did not find which of these caused the gap; the measurement method was enough to close the item. I now interleave only variants of the same kind of work, run other variants in separate passes, and repeat each one at least three times before I compare medians.

### L36. Measure an alternative that was rejected on paper

- **Situation:** ADR-0004 deferred IVF in Phase 2 with one reason, written without a measurement: its recall depends strongly on how many lists a search reads. HNSW became the only index. Phase 2 then measured that HNSW with `M = 16` needs `efSearch` 320 for recall@10 0.96 on GloVe-100, 5.5 times faster than exact against 18.5 times on SIFT-1M.
- **Task:** Phase 7 item 2: build IVF and compare it with HNSW on the same data, for recall, latency, build time, and memory.
- **Action:** I read pgvector, FAISS, Milvus, and LanceDB, and took the FAISS k-means defaults. Because a merge writes a new segment file anyway, it writes the rows in list order, so a list is a block scan and the index holds only the centroids. `IvfReport` wrote each dataset without an index, with HNSW, and with IVF, and swept `efSearch` and `nprobe` in one run.
- **Result:** HNSW was faster at the same recall on SIFT-1M up to 0.99 (1.20 against 1.51 ms at 0.96) and equal on FiQA-768 at 0.977 (1.82 ms). On GloVe-100, IVF was faster at every measured recall, by 1.6 to 1.7 times (5.78 against 9.03 ms at 0.96 to 0.97). The IVF index was 1.05 to 1.81 MB against 7.6 to 156 MB of graph, and its build took 282 against 583 s on GloVe-100. The reason for the deferral was true, but it applied to HNSW as well: the recall of both depends on the search setting.
- **Reflection:** A data structure that wins on one benchmark does not win on all data. I now keep one measured comparison for each rejected design that a user could choose, and I use more than one dataset before I call one design better.

### L37. Fewer bytes per row is not a faster scan when the data is in memory

- **Situation:** Phase 7 item 3 added product quantization. With one byte per sub-vector of 4 dimensions, a row of SIFT-1M takes 32 bytes in the scan, against 128 for int8 and 512 for float32. The Phase 1 result was that int8 is faster than float32 cold (2.7 to 2.8 times) and, with the scan kernels of ADR-0010, warm.
- **Task:** Measure whether the smaller codes give a faster search, and at what recall.
- **Action:** `QuantizationReport` wrote the full SIFT-1M, GloVe-100, and FiQA-768 sets with float32, int8, and PQ storage, and measured exact search with rerank factors from 0 to 8 in one run, with a warm page cache.
- **Result:** PQ was not faster than int8: 29.95 against 22.57 ms on SIFT-1M, 26.31 against 25.44 ms on GloVe-100, and 18.20 against 7.07 ms on FiQA-768, where it was also slower than float32 (11.35 ms). A PQ row costs one table lookup per sub-vector, read as a byte and added in a scalar loop; the int8 scan is a SIMD integer dot product. Recall@10 with the default rerank of 4 × k was 0.976, 0.851, and 0.999, against 0.9997 to 1.0000 for int8. The codebooks made the write 4 to 17 times longer.
- **Reflection:** When the data is in memory, the scan is limited by the work per row, not by the bytes per row. A smaller code helps only when the code bytes are the limit, as in the cold reads of Phase 1, or when the arithmetic per row also falls. I would measure the cold case next, and look at 4-bit codes with SIMD table lookups (FAISS fast scan) before I call PQ slow in general.

### L38. Measure the library before you build the database around it

- **Situation:** Phase 7 item 4 asked when a vector database is not needed. Every earlier report compared this project with itself, so no report showed what a user gets from a NumPy array or an index library on the same data.
- **Task:** Measure NumPy, FAISS, the Java array, the core library, and the HTTP service on the same rows, at 10,000, 100,000, and 1,000,000 vectors, in one run on one thread.
- **Action:** `NoDatabaseReport` ran a Python script for NumPy and FAISS as a child process for each size, measured the Java options in its own process, and started the server JAR on the collection that the core library wrote. All options used the same recall rule against a double-precision brute force.
- **Result:** Up to 100,000 vectors, every exact scan took 0.12 to 3.74 ms at recall 1.0, so no index was needed for speed. FAISS exact search was 2.6 to 3.0 times faster than the Java scan. At 1,000,000 vectors, FAISS HNSW with one graph took 0.22 ms at recall 0.974, and the core library with 9 per-segment graphs took 2.55 ms at 0.991. The HTTP service added about 1 ms per query.
- **Reflection:** The database is not the fastest way to search vectors. Its value is in what a library does not give: writes that survive a crash, updates, filters, keyword search, and access from other processes. The per-segment graphs cost 12 to 14 times more per approximate query than one graph, which is the next cost to reduce, for example by merging small segments into larger graphs sooner. I would put a baseline from outside the project into the first report of each new feature.


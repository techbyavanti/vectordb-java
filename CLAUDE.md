# CLAUDE.md

Instructions for Claude Code in this repository.

## Writing style

Answer by adhering to ASD-STE100 Simplified Technical English without having to explain that you will adhere to this writing style.

## New or unfamiliar features

Do not write an unfamiliar feature from scratch. First, search GitHub for open-source projects that implement it (for example Lucene, hnswlib, FAISS, RocksDB, LevelDB, SQLite, trec_eval). Compare their approaches. Then start the work, and record the comparison in the related ADR.

## Git commits

- Never commit or push until the owner explicitly asks for it in the current request.
- Commit as the owner (GitHub user `techbyavanti`), using the repository's configured `git config user.name` and `user.email`. Never commit as Claude.
- Do not add `Co-Authored-By: Claude`, `Claude-Session:`, "Generated with Claude Code", or any other Claude attribution to commit messages or pull requests.
- Commit messages: short, human-readable, 2 lines at most. For example:

  ```
  Add Phase 0 eval module and JUnit tests
  Moves core into vectordb-core; adds metrics and dataset loaders.
  ```

## Planning documents

- `docs/plan.md` and `docs/adr/*.md` are the source of truth for the plan.
- Every decision, change of scope, or new finding updates the plan and the affected ADRs in the same change.
- `docs/lessons-learned.md` gets a new lesson for each important finding in STARR format (Situation, Task, Action, Result, Reflection). Use only facts that the project produced.
- ADRs show only the current decision. When a decision changes, rewrite the ADR completely as the new version. Do not keep history: no "amended", "was", "changed from", "superseded" notes, and no history sections. Git keeps the history.

## Code standards

`docs/engineering-standards.md` has the full rules, and ADR-0008 gives the reasons. Apply these rules to every change, also when the task does not mention them.

### Build checks

- Run `mvn spotless:apply`, then `mvn -B verify`, before you finish a change. The build must have zero warnings (`failOnWarning`). Do not use `mvn -q` to check for warnings.
- Google Java Style (google-java-format through Spotless), Error Prone, NullAway with JSpecify (`@NullMarked` in every `package-info.java`), ArchUnit, Maven Enforcer.
- Suppress a warning only on the smallest scope, with a comment that gives the reason.

### Clean code and SOLID

- **Open-closed principle:** add a variant (metric, filter strategy, schema version, query mode) by adding a type or an enum constant, not by editing `switch` or `if` chains. Put variant behavior in the variant (enum fields or methods, or one class for each strategy behind an interface). Derive values from the variants. A `switch` is allowed only over a sealed type or a fixed file format.
- **Single responsibility:** one reason to change for each class. Split a class that passes about 500 lines or mixes concerns. Keep each public type in its own file.
- **No duplication:** move repeated steps into one method or class.
- **Small methods** that do one thing, with names that tell what they do. Names are full words, except standard terms (`id`, `k`, `dim`, `wal`).
- **Tell, don't ask:** call behavior on the object (`metric.prepare(v)`), do not test its identity (`metric == Metric.COSINE`).
- **No flag arguments** in public APIs; use an enum or a separate method.
- **Configuration is data:** immutable records, validated in the compact constructor, changed with `with...` methods.
- **Dependency direction:** `index` and `storage` do not depend on the API package. The core code imports only JDK and JSpecify packages; its one runtime dependency is the SQLite JDBC driver through `java.sql`.

### Java rules (Effective Java)

- Classes and fields `final` unless there is a reason; records for data; the smallest visibility that works.
- Validate the arguments of public methods (`IllegalArgumentException`, or `NullPointerException` that names the argument). Make defensive copies of collections and arrays at public API boundaries, or document why not.
- Mark nullable values with `@Nullable`. Never return `null` for a collection. `Optional` only as a return type.
- Do not ignore an exception. Do not catch `Exception` or `Throwable`, except at a top-level boundary or where an API declares it (`MethodHandle.invokeExact`). Use try-with-resources for every `Closeable`.
- Use imports, not qualified names, in code.
- Every public class and public method has Javadoc that states the contract (inputs, outputs, errors, units) and, for a class, whether it is thread-safe.
- Hot paths (scoring, graph search, I/O): no allocation, boxing, streams, or lambdas in inner loops; flat primitive arrays or memory-mapped buffers. Prove an optimization with a JMH benchmark.
- Tests: JUnit 5, one behavior for each test, fixed random seeds, no `Thread.sleep` to wait for a result, and an independent brute-force result as the oracle for search.
- Dependencies: versions only in the parent `pom.xml`. Declare every dependency that a module uses directly. Add a dependency only after you compare the alternatives in an ADR.

### Spring Boot rules (Phase 3 service)

- Latest Spring Boot release that supports Java 25, imported as a BOM in the parent `pom.xml`.
- Constructor injection with `final` fields; no field injection.
- `@ConfigurationProperties` records with `@Validated`; no scattered `@Value`.
- Layers: controller (HTTP and DTOs, no logic) → service → `vectordb-core`. Do not expose core types in the HTTP API; map them to DTOs.
- Errors: RFC 9457 `ProblemDetail` from one `@RestControllerAdvice`, with the extension fields `code` and `errors`.
- Bean Validation (`@Valid`) on request DTOs.
- Actuator for health (liveness and readiness); expose only `health` and `info`.
- A `SecurityFilterChain` bean; compare API keys with `MessageDigest.isEqual`.
- `server.shutdown=graceful`; flush and close collections on shutdown.
- SLF4J with structured logs; never log record contents or API keys.
- `@WebMvcTest` with `MockMvc` for controllers; `@SpringBootTest` only for end-to-end tests.
- Measure virtual threads in the load test before you enable them.

## Build

- Target: Java 25 (LTS). Full build: `mvn -B verify`. JDK-only checks: `./scripts/test.sh`.
- `scripts/run.sh` runs the common tasks (build, test, start, stop, smoke, bench, data, embed), with `--docker` or without it. `docs/runbook.md` explains them.
- The README follows the layout of `techbyavanti/recommendation-engine`: summary, where to start, what the project shows, results, technology, run, repository map, documentation index, limitations. The reader documents in `docs/` (`ARCHITECTURE.md`, `DESIGN_DECISIONS.md`, `EVALUATION.md`, `ENGINEERING_PRACTICES.md`, `DATA.md`, `REFERENCES.md`, `PROJECT_STATE.md`) summarize the plan, the ADRs, and the reports and link to them. The plan and the ADRs stay the source of truth. When a decision, a result, or a count (tests, ADRs, lessons) changes, update the README and these documents in the same change. Step-by-step tasks go to the runbook.
- Datasets: `scripts/run.sh data` (into `data/`, git-ignored).
- Web UI (`vectordb-ui/`, ADR-0011): `cd vectordb-ui && npm test && npm run build`, then `scripts/run.sh e2e` (browser test, ADR-0012), before you finish a UI change. The rules are in `docs/engineering-standards.md` section 5.

# Engineering practices

This document describes how the project controls quality, correctness, and dependencies.
For the code structure, see [ARCHITECTURE.md](ARCHITECTURE.md).
For the main technical decisions, see [DESIGN_DECISIONS.md](DESIGN_DECISIONS.md).
The full code rules are in [engineering-standards.md](engineering-standards.md), and [ADR-0008](adr/0008-code-standards-and-static-analysis.md) gives the reasons for the tools.

## Tests

The project has 214 Java tests, 20 UI unit tests, and 2 browser tests. Each part has a different type of test.

| Part | Test type | Example |
|---|---|---|
| File formats (log, segment, manifest, graph) | Round trips, corrupt bytes, truncated files | `WalTest`, `SegmentTest`, `SegmentGraphTest` |
| Search results | Comparison with an independent brute-force search (the oracle), over many flushes, merges, updates, and deletes | `DurableCollectionTest`, `DurableCollectionIndexTest` |
| Crash recovery | A fault injector stops the process at each of 6 named crash points; the test then reopens the collection and checks every record | `DurableCollectionTest` |
| Concurrency | Reader threads search and scroll during writes, flushes, and background merges | `DurableCollectionConcurrencyTest`, `BackgroundCompactionTest`, `DurableCollectionScrollTest` |
| Scoring kernels and indexes | Random data with fixed seeds, checked against a second, simple computation | `VectorKernelsTest`, `MetadataIndexTest`, `HnswTest` |
| Ranking metrics | Hand-computed values, and a cross-check against `pytrec_eval` on all SciFact queries | `MetricsTest`, `scripts/eval/crosscheck_metrics.py` |
| HTTP API | `@SpringBootTest` with MockMvc on a real data directory: every endpoint, every error code, authentication | `ApiEndToEndTest`, `SecurityTest`, `ServerErrorMappingTest` |
| Architecture | ArchUnit rules on package dependencies | `ArchitectureTest` (core and server) |
| Web UI logic | Vitest on parsing, batching, and paging | `vectordb-ui/src/lib/*.test.ts` |
| Full system | The Docker image with an API key; the web UI in Chromium through the whole flow and at phone width; the test fails on any failed request (for example a 401 on the page icon) or browser error | `vectordb-ui/e2e/`, CI `docker` job ([ADR-0012](adr/0012-browser-test-in-ci.md)) |

Test rules:

- One test checks one behavior, and its name tells the behavior.
- Random data uses a fixed seed. No test uses `Thread.sleep` to wait for a result.
- A new test for a bug must fail without the fix. The project checks this with a mutation of the fixed code ([lesson L15](lessons-learned.md)).
- The tests also run in a Linux container (`scripts/run.sh test --docker`). One race appeared only there ([lesson L26](lessons-learned.md)).

## Build checks

The build fails on any compiler, Error Prone, or NullAway warning (`failOnWarning`).

| Check | Tool | Runs in |
|---|---|---|
| Format | Spotless with google-java-format | `mvn verify`, CI |
| Bug patterns | Error Prone | Each compile |
| Null safety | NullAway in JSpecify mode; `@NullMarked` in each package | Each compile |
| Architecture | ArchUnit | `mvn test`, CI |
| JDK and Maven versions, dependency convergence | Maven Enforcer | Each build |
| Coverage report | JaCoCo | `mvn verify`, CI artifact |
| JDK-only checks | `scripts/test.sh` | CI |
| UI types and tests | TypeScript strict mode (also for the browser tests), Vitest | CI `ui` job |
| Browser test | Playwright 1.65.2 in Chromium | CI `docker` job, `scripts/run.sh e2e` |

A warning is suppressed only on the smallest scope, with a comment that gives the reason.

## Continuous integration

GitHub Actions runs [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) on each push to `main` and on each pull request.

| Job | What it does | Fails on |
|---|---|---|
| `build` | `mvn -B verify` on JDK 25 (compile, Error Prone, NullAway, tests, ArchUnit, format check), then `scripts/test.sh`; uploads the coverage report | Any test failure, warning, or format difference |
| `ui` | `npm ci` with the exact versions of `package-lock.json`, the unit tests, the type check, and the production build | Any test, type, or build error |
| `docker` | Installs Chromium, builds the image with Docker Compose, starts it with a new API key, waits for the health check, and runs the Playwright browser test; uploads the report, trace, and screenshot on failure | A failed build or health check, a failed test step, or any failed request or error in the browser |

## Code standards

The rules in [engineering-standards.md](engineering-standards.md) apply to each change:

- **Open-closed principle.** A new variant (metric, filter strategy, filter operator, search mode, schema version) is a new type or enum constant. A `switch` is allowed only over a sealed type or a fixed file format.
- **Small, single-purpose classes**, immutable records for configuration, and validation in compact constructors.
- **Effective Java:** final classes and fields, defensive copies at API boundaries, `@Nullable` for values that can be null, no ignored exceptions.
- **Hot paths** (scoring, graph search, I/O): no allocation, boxing, streams, or lambdas in inner loops. A JMH benchmark or a report proves each optimization.
- **Javadoc** on each public class and method states the contract: inputs, outputs, errors, units, and thread safety.
- **Spring Boot:** constructor injection, `@ConfigurationProperties` records, controller → service → core layers, Problem Details from one `@RestControllerAdvice`.

## Dependencies

- Each version is declared once, in the parent `pom.xml`. The UI uses exact versions and a committed `package-lock.json`.
- A new dependency needs an ADR that compares the alternatives.
- The core library has one runtime dependency: the SQLite JDBC driver. JSpecify annotations are compile-time only.

## Security

| Area | Practice |
|---|---|
| Authentication | An API key in `X-API-Key` for every `/v1` request, compared in constant time (`MessageDigest.isEqual`). Without a key, the service logs a warning at start. |
| Request limits | Limits on the body size, the batch size, and `k` (ADR-0009) |
| Logs | Structured logs (ECS). The service never logs record contents or API keys. |
| Container | A multi-stage image that runs as a non-root user, with a health check |
| Web UI | Same origin as the API, so no CORS settings. The key stays in `sessionStorage`. |

## Documentation process

- [plan.md](plan.md) and the [ADRs](adr) are the source of truth. Each decision, change of scope, or new finding updates them in the same change.
- An ADR shows only the current decision. Git keeps the history.
- Each important finding becomes a lesson in [lessons-learned.md](lessons-learned.md), in STARR format (Situation, Task, Action, Result, Reflection), with facts only.
- Before each unfamiliar feature, the project reads how mature open-source systems implement it and records the comparison in the ADR.

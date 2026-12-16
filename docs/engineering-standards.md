# Engineering Standards

These rules apply to all code in this repository. The build enforces the rules marked **[build]**. Code review enforces the other rules. ADR-0008 gives the reasons for the tools.

## 1. Sources

| Source | Used for |
|---|---|
| [Google Java Style Guide](https://google.github.io/styleguide/javaguide.html) ([google/styleguide](https://github.com/google/styleguide)) | Format, naming, Javadoc, and general style |
| [google-java-format](https://github.com/google/google-java-format) | Automatic format to the Google style |
| [Error Prone](https://github.com/google/error-prone) | Compile-time bug patterns |
| [NullAway](https://github.com/uber/NullAway) and [JSpecify](https://github.com/jspecify/jspecify) | Null safety at compile time. Spring Framework 7 uses JSpecify annotations for its own null safety. |
| [ArchUnit](https://github.com/TNG/ArchUnit) | Architecture rules as tests |
| [Spring Boot reference documentation](https://docs.spring.io/spring-boot/) and [spring-petclinic](https://github.com/spring-projects/spring-petclinic) | Spring Boot structure, configuration, testing, and build checks |
| *Effective Java*, 3rd edition (J. Bloch) | API design, immutability, exceptions |

## 2. Build checks

| Check | Tool | Command | Runs in |
|---|---|---|---|
| Format **[build]** | Spotless + google-java-format | `mvn spotless:apply` fixes, `mvn verify` checks | `verify`, CI |
| Bug patterns **[build]** | Error Prone | `mvn compile` | every compile |
| Null safety **[build]** | NullAway, JSpecify mode | `mvn compile` | every compile |
| Architecture **[build]** | ArchUnit tests | `mvn test` | `test`, CI |
| JDK and Maven version, dependency convergence **[build]** | Maven Enforcer | `mvn validate` | every build |
| Coverage report | JaCoCo | `mvn verify`, then `*/target/site/jacoco/` | `verify`, CI artifact |
| JDK-only checks | `scripts/test.sh` | `./scripts/test.sh` | CI |

The build must have zero compiler, Error Prone, and Maven warnings. The compiler plugin has `failOnWarning`, so a compiler, Error Prone, or NullAway warning fails the build. Do not use `mvn -q` to check for warnings: it hides them. If you must suppress a warning, use `@SuppressWarnings("<CheckName>")` on the smallest scope, and write a comment that gives the reason.

## 3. Java rules

### Format and naming

1. Use the Google Java Style Guide. Run `mvn spotless:apply` before you commit.
2. Names tell what a thing is or does. Do not use abbreviations, except standard terms (`id`, `k`, `dim`, `wal`).

### Null safety

1. Every package has a `package-info.java` with `@NullMarked` **[build]**.
2. Mark a value that can be null with `@Nullable` (`org.jspecify.annotations`). All other types are non-null.
3. Do not return `null` for a collection. Return an empty collection.
4. Use `Optional` only as a return type. Do not use it for fields or parameters.

### Design

1. Make classes `final` and fields `final` unless there is a reason not to. Use records for data.
2. Make defensive copies of input collections and arrays at public API boundaries (`List.copyOf`, `clone`).
3. Use the smallest visibility that works. Package-private is the default for internal classes.
4. Validate the arguments of public methods. Throw `IllegalArgumentException` or `NullPointerException` with a message that names the argument.
5. Do not catch an exception and then ignore it. Do not catch `Exception` or `Throwable`, except at a top-level boundary.
6. Use try-with-resources for every `Closeable`.
7. Every public class states in its Javadoc whether it is thread-safe.
8. The core code imports only JDK and JSpecify packages. Its one runtime dependency is the SQLite JDBC driver, used only through `java.sql` (ADR-0007) **[build: ArchUnit]**.

### Clean code and SOLID

1. **Open-closed principle.** Add a variant (a metric, a filter strategy, a schema version, a query mode) by adding a type or a constant, not by editing a `switch` or an `if` chain in many places.
   - Put behavior that depends on a variant in the variant: enum constants with fields or methods (`Metric`), or one class for each strategy behind an interface (`FilterStrategy` and `GraphFilter`).
   - Derive values from the variants. For example, the schema version is the number of migrations.
   - A `switch` is allowed over a sealed type or a fixed file format: the compiler checks that it is exhaustive.
2. **Single responsibility.** A class has one reason to change. When a class passes about 500 lines, or mixes concerns (for example, search and storage, or configuration and behavior), split it. `DurableCollection` keeps the write path and the locking; segment search, new segments, and options are separate classes.
3. **No duplication.** When two methods repeat the same steps (for example, flush and compaction both write a segment), move the steps into one class.
4. **Small methods.** A method does one thing at one level of detail. Name helper methods after what they do.
5. **Configuration is data.** Options are immutable records with validation in the compact constructor and `with...` methods for changes. Each public configuration type has its own file.
6. **No flag arguments in public APIs.** Use an enum or a separate method. A `boolean` parameter is allowed in package-private hot paths, where it is computed once per query.
7. **Tell, don't ask.** Ask an object for its behavior (`metric.prepare(vector)`), not for its identity (`metric == Metric.COSINE`).
8. **Dependency direction.** Low-level packages (`index`, `storage`) do not depend on the API package. ArchUnit checks this **[build]**.
9. **No ignored exceptions.** A `catch` block handles the exception, stores it for a later caller, or throws it again. A comment alone is not handling.
10. **Imports, not qualified names.** Do not write `java.util.Objects.requireNonNull` in code; import the type.

### Performance-critical code (scoring, graph search, I/O)

1. Do not allocate objects in the inner loop.
2. Do not use boxed types, streams, or lambdas in the inner loop.
3. Use flat primitive arrays or memory-mapped buffers. Do not use `float[][]` for vector storage.
4. Prove each optimization with a JMH benchmark (`vectordb-bench`). Record the result under `benchmarks/reports/`.
5. Put each vector inner loop (dot product, distance, int8 codes) in `VectorKernels` (ADR-0010), with a scalar version and a Vector API version. Only `PanamaKernels` may import `jdk.incubator.vector`; ArchUnit checks this **[build]**. A test compares both versions with a reference.

### Javadoc

1. Every public class and public method has Javadoc.
2. Javadoc tells the contract: inputs, outputs, errors, thread safety, and units.

### Tests

1. Use JUnit 5. One test checks one behavior. The test name tells the behavior.
2. Compare search results with an independent brute-force result (oracle).
3. Use fixed random seeds. Do not use `Thread.sleep` to wait for a result.
4. Each crash point in ADR-0001 has a crash test.
5. Relevance metrics are checked against `pytrec_eval` (`scripts/eval/crosscheck_metrics.py`).

### Dependencies

1. Declare every version in the parent `pom.xml` (`dependencyManagement` or properties). Modules do not declare versions.
2. Add a dependency only after you compare the alternatives. Record the decision in an ADR.

## 4. Spring Boot rules (Phase 3)

1. **Version.** Use the latest Spring Boot release that supports Java 25. Import `spring-boot-dependencies` as a BOM in the parent `pom.xml`.
2. **Injection.** Use constructor injection with `final` fields. Do not use field injection or `@Autowired` on fields.
3. **Configuration.** Use `@ConfigurationProperties` records with `@Validated`. Do not spread `@Value` annotations through the code.
4. **Layers.** Controller (HTTP and DTOs) → service → `vectordb-core`. Controllers contain no logic. Do not expose core types in the HTTP API. Map them to DTOs.
5. **Errors.** Use RFC 9457 Problem Details (`ProblemDetail`) from one `@RestControllerAdvice`. Add the extension fields `code` and `errors` (a list of `field` and `message`).
6. **Validation.** Use Bean Validation (`@Valid`) on request DTOs.
7. **Health.** Use Spring Boot Actuator for health (liveness and readiness). Expose only `health` and `info`.
8. **Security.** Configure a `SecurityFilterChain` bean. Compare API keys with `MessageDigest.isEqual`.
9. **Shutdown.** Set `server.shutdown=graceful`. Flush the memtable and close collections on shutdown.
10. **Logging.** Use SLF4J. Use structured logs (`logging.structured.format.console`). Do not log record contents or API keys.
11. **Tests.** Use `@WebMvcTest` with `MockMvc` for controllers. Use `@SpringBootTest` only for end-to-end tests.
12. **Threads.** Measure virtual threads (`spring.threads.virtual.enabled`) in the load test before you enable them.

## 5. Web UI rules (Phase 5, ADR-0011)

1. **Language.** TypeScript in strict mode (`strict`, `noUncheckedIndexedAccess`, `exactOptionalPropertyTypes`). `npm run build` type-checks first and fails on any error.
2. **Dependencies.** Only `react` and `react-dom` at run time. Pin exact versions, at least two weeks old, and commit `package-lock.json`. Add a dependency only after you compare the alternatives in an ADR.
3. **Structure.** API calls only in `src/api/client.ts`. Pure logic (parsing, batching, request syntax) in `src/lib/`, with Vitest tests. Pages get their data through `PageProps`.
4. **Open-closed.** A new page, search mode, or fusion setting is one entry in a table (`PAGES`, `MODES`, `FUSION_FIELDS`), not a new `if` chain.
5. **Storage.** The API key lives only in `sessionStorage`. Guard every storage access with `try`/`catch`; the UI must work when storage is blocked. Never write the key to the console history or to logs.
6. **Errors.** Show the `code`, `detail`, and field errors of the Problem Details response to the user.
7. **Layout.** Color tokens for light and dark themes; no horizontal page scroll at phone width (390 px).
8. **Checks.** `npm test` and `npm run build` pass before a change is done; the CI job `ui` runs both.
9. **Browser test (ADR-0012).** A change to a page, a label, or a flow also changes `e2e/` when the test uses it, and `scripts/run.sh e2e` passes. The test finds elements by role and label, as a user does, not by CSS class. A new kind of check gets a mutation run: break the code on purpose and see the test fail.

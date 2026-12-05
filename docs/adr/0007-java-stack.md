# ADR-0007: Java 25 (LTS) stack, no core runtime dependencies, Spring Boot service

Status: Accepted
Date: 2026-12-04

## Context

Java 25 is the latest LTS release. Java 27 is the latest general-availability release (15 September 2026), but it is not LTS and has a short support window. A database is long-lived infrastructure, so the project targets the LTS release.

## Decision

1. **Target:** `maven.compiler.release` = 25 (LTS).
2. **Modules:**
   - `vectordb-core`: the database library.
   - `vectordb-eval`: dataset loaders and ranking metrics. It does not depend on the core.
   - `vectordb-bench`: JMH benchmarks and baseline reports. Not published.
   - `vectordb-server` (Phase 3): the Spring Boot service.
3. **Core dependencies:** no runtime dependencies. The core uses only the JDK. JSpecify nullness annotations are a compile-time dependency (`optional`), and they are not needed at run time. An ArchUnit test enforces this rule.
4. **Other dependencies:**
   - Test and build: JUnit 5, ArchUnit, JMH, Error Prone, NullAway (ADR-0008).
   - `vectordb-eval`: Jackson, to read dataset JSON.
   - `org.xerial:sqlite-jdbc` in Phase 1, for the records table, the manifest, and the FTS5 index.
   - Spring Boot in Phase 3, for the service.
5. **Vector API:** not used. It is still an incubator feature in JDK 25. Plain loops are used. Revisit when it is final.
6. **Memory limits:** A Java array holds at most about 2^31 elements. Segments are mapped in chunks of at most 2^30 bytes. The memtable is capped at 10,000 records per collection, which stays far below the limit.
7. **Local checks:** `scripts/test.sh` compiles the core and runs its checks with the JDK only, without a Maven run and without network access. It needs the JSpecify jar from the local Maven cache. `JAVA_RELEASE` lets the script run on an older JDK for local work.
8. **CI:** GitHub Actions on JDK 25 runs `mvn -B verify` and `scripts/test.sh`.

## Consequences

- The first Maven build needs access to Maven Central.
- A result measured on another JDK does not prove behavior on JDK 25. CI confirms the build and the tests on JDK 25.
- Language and library features added after Java 25 are not available until the target moves to the next LTS.

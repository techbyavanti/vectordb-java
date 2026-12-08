# ADR-0007: Java 25 (LTS) stack, JDK-only core code, Spring Boot service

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
   - `vectordb-server`: the Spring Boot HTTP service (ADR-0009). It depends on the core; the core does not depend on it.
   - `vectordb-ui`: the web UI (ADR-0011), an npm project (React, Vite, TypeScript), not a Maven module. The service serves its build from a folder, so the Maven build does not need Node.
3. **Core dependencies:** the core code uses only JDK packages, including `java.sql` (JDBC). Its one runtime dependency is the SQLite JDBC driver, loaded through JDBC (from Phase 1). JSpecify nullness annotations are a compile-time dependency (`optional`), and they are not needed at run time. An ArchUnit test enforces that the core code imports only JDK and JSpecify packages.
4. **Other dependencies:**
   - Test and build: JUnit 5, ArchUnit, JMH, Error Prone, NullAway (ADR-0008).
   - `vectordb-eval`: Jackson, to read dataset JSON.
   - `org.xerial:sqlite-jdbc` in Phase 1, for the records table, the manifest, and the FTS5 index.
   - Spring Boot 4.2.0 (Spring Framework 7) and springdoc-openapi 3.2.1, for the service only.
   - Web UI: `react` and `react-dom` at run time; Vite, TypeScript, Vitest, and the React type packages to build and test. Exact versions, at least two weeks old, locked in `package-lock.json`.
   - Versions: the parent `pom.xml` imports the `spring-boot-dependencies` BOM, so the whole build uses one set of versions for JUnit (Jupiter 6), Jackson, AssertJ, and Mockito. The parent keeps its own versions for the libraries that the BOM does not manage (SQLite JDBC, JSpecify, ArchUnit, JMH, Error Prone, NullAway).
   - The compiler keeps parameter names (`-parameters`), which Spring MVC needs for path variables.
5. **Vector API:** optional, in one class (ADR-0010). The Vector API (`jdk.incubator.vector`) is still an incubator module in JDK 25 and 26, so it is not a requirement:
   - `PanamaKernels` is the only class that imports it, and nothing refers to that class by type. `KernelLoader` creates it through reflection only when the JVM can read the module; otherwise the core uses `ScalarKernels`, and logs one message. ArchUnit checks this.
   - The core module compiles with `--add-modules jdk.incubator.vector` and `-Xlint:-incubating`. That is the only lint warning that is turned off.
   - `scripts/run.sh`, the Docker image, the benchmarks, and the tests start the JVM with `--add-modules jdk.incubator.vector`. The JVM then prints one notice (`Using incubator modules`). `scripts/test.sh` runs the core checks with and without the module.
6. **Memory limits:** A Java array holds at most about 2^31 elements. Segments are not heap arrays: they are mapped as `MemorySegment`s (Foreign Function and Memory API, final since Java 22), which have no 2 GiB limit. The memtable is capped at 10,000 records per collection, which stays far below the array limit.
7. **Local checks:** `scripts/test.sh` compiles the core and runs its checks with the JDK only, without a Maven run and without network access. It needs the JSpecify jar from the local Maven cache. `JAVA_RELEASE` lets the script run on an older JDK for local work.
8. **Native access:** the SQLite driver loads a native library. Tests run with `--enable-native-access=ALL-UNNAMED`, and applications that use the core must set it (ADR-0003).
9. **CI:** GitHub Actions on JDK 25 runs `mvn -B verify` and `scripts/test.sh`.

## Consequences

- The first Maven build needs access to Maven Central.
- A result measured on another JDK does not prove behavior on JDK 25. CI confirms the build and the tests on JDK 25.
- Language and library features added after Java 25 are not available until the target moves to the next LTS.
- An incubator API can change in each JDK release. `PanamaKernels` uses only operations that have not changed since JDK 21 (loads from arrays and memory segments, `fma`, `convertShape`, `reduceLanes`). A JDK upgrade runs `VectorKernelsTest`, which compares both kernel sets with a reference.

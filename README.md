# vectordb (Java)

A general-purpose vector database in Java. The core has no runtime dependencies.

Status: Phase 1 in progress. The in-memory exact collection works. Write-ahead log, segments, and
quantization are not built yet. See `docs/plan.md` once it is updated.

## Requirements

- JDK 27 (target). JDK 21 or later also works for running the checks with `JAVA_RELEASE=21`.
- Git Bash, WSL, macOS, or Linux for the script. On Windows, use Git Bash or WSL.

## Run the checks

macOS / Linux / Git Bash / WSL:

```bash
./scripts/test.sh
```

If your JDK is older than 27:

```bash
JAVA_RELEASE=21 ./scripts/test.sh
```

Expected output ends with `passed=35 failed=0`.

## Run the benchmark

```bash
mkdir -p build/bench
javac -d build/bench -cp build/classes benchmarks/ExactBench.java
java -cp build/classes:build/bench dev.vectordb.bench.ExactBench
```

On Windows, replace `:` in the classpath with `;`.

## Maven (optional)

```bash
mvn -B package
```

Maven needs internet access to Maven Central on the first run.

## License

MIT (see `LICENSE` when added).

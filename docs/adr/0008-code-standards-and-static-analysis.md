# ADR-0008: Code standards and static analysis

Status: Accepted
Date: 2026-12-04

## Context

The project needs one code style and automatic checks that many engineers and companies trust. The checks must run on every build, on JDK 25, with little configuration. The rules are in `docs/engineering-standards.md`.

## Options compared

Data from GitHub on 2026-12-04 (stars are approximate).

### Style and formatter

| Option | Adoption | Notes |
|---|---|---|
| Google Java Style + google-java-format | styleguide about 40k stars; formatter about 6k stars | Most-used public Java style. One fixed format, no options to argue about. Checkstyle ships a matching configuration. |
| palantir-java-format | about 0.9k stars | Google style with 120 columns and 4-space indents. Smaller community. |
| spring-javaformat | about 1k stars | The Spring team's style (tabs). Used mainly in Spring projects. |

### Static analysis

| Option | Adoption | Notes |
|---|---|---|
| Error Prone | about 7k stars | Runs in `javac`. Finds bugs at compile time. Used at Google and in many large projects. |
| SpotBugs | about 4k stars | Bytecode analysis after compile. Slower, more false positives. |
| Checkstyle | about 10k stars | Style rules. Overlaps with the formatter. |

### Null safety

| Option | Adoption | Notes |
|---|---|---|
| NullAway + JSpecify | NullAway about 4k stars; JSpecify is the standard set of nullness annotations | Fast, runs as an Error Prone check. Spring Framework 7 uses JSpecify annotations. |
| Checker Framework | Strong, but slower and needs more annotations | |

### Architecture rules

| Option | Adoption | Notes |
|---|---|---|
| ArchUnit | about 4k stars | Architecture rules as JUnit tests. |

The repositories named "Java best practices" or "Spring Boot best practices" on GitHub are small (fewer than 1,500 stars) and personal. They are not used as sources.

## Decision

1. Style: Google Java Style, applied by google-java-format through the Spotless Maven plugin. `mvn verify` fails on a format difference.
2. Static analysis: Error Prone on every compile. The compiler plugin sets `failOnWarning`, so every compiler, Error Prone, and NullAway warning fails the build.
3. Null safety: NullAway in JSpecify mode, as an error. Every package is `@NullMarked`. JSpecify is a compile-time dependency only (`optional`).
4. Architecture: ArchUnit tests check the ADR rules, starting with "the core depends only on the JDK" (ADR-0007).
5. Build hygiene: Maven Enforcer (JDK 25 or later, Maven 3.9 or later, dependency convergence) and a JaCoCo coverage report.
6. CI: GitHub Actions runs `mvn -B verify` and `scripts/test.sh` on JDK 25.
7. Spring Boot rules follow the Spring Boot reference documentation and spring-petclinic. They apply from Phase 3.

## Consequences

- The code uses 2-space indents and 100-column lines.
- Error Prone needs `--add-exports` flags for `jdk.compiler`. They are in `.mvn/jvm.config`.
- `scripts/test.sh` needs the JSpecify jar from the local Maven cache (one `mvn verify` puts it there).
- A new warning fails the build. Suppressions need a reason in a comment.
- No coverage minimum is set yet. Phase 1 sets one after the storage engine exists.

## Alternatives considered

- **Checkstyle with the Google configuration.** It overlaps with google-java-format. Possible later for Javadoc rules.
- **SpotBugs.** Overlaps with Error Prone and is slower. Not used.
- **Checker Framework.** Stronger checks, but slower builds and more annotations. Not used.

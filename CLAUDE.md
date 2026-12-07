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

- Follow `docs/engineering-standards.md` (Google Java Style, Error Prone, NullAway with JSpecify, ArchUnit; Spring Boot rules for Phase 3). ADR-0008 gives the reasons.
- Run `mvn spotless:apply` before you finish a change. The build must have zero warnings.

## Build

- Target: Java 25 (LTS). Full build: `mvn -B verify`. JDK-only checks: `./scripts/test.sh`.
- Datasets: `./scripts/setup-python.sh`, then `./scripts/datasets/fetch.sh` (into `data/`, git-ignored).

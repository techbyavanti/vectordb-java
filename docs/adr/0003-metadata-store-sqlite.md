# ADR-0003: Metadata store is SQLite (through JDBC)

Status: Accepted
Date: 2026-12-04

## Context

Each record has an ID, a JSON metadata object, and optional text. The store must find records by ID, filter by metadata, and run keyword search. By default, it must run without a separate server.

## Decision

Use SQLite through the `sqlite-jdbc` driver (`org.xerial:sqlite-jdbc`) for:

- The records table, keyed by record ID: metadata (JSON), text, sequence number, and location (segment and row). The location is empty while the record is in the memtable.
- The FTS5 keyword index over all records (ADR-0006).
- Collection configuration, the segment manifest, and the generation number (ADR-0001).

Write rules:

- Upsert and delete write the records table and the FTS5 rows at write time, in one transaction per batch, after the WAL append.
- WAL replay writes the same rows again. The result is the same (idempotent).
- A flush or a compaction writes the record locations in the manifest transaction.

## Consequences

- The core has no SQLite dependency before Phase 1.
- The driver must include FTS5. Verify this in the first Phase 1 build.
- Vectors stay out of SQLite (ADR-0001). The location links each record to its vector.
- Each write batch causes one SQLite transaction. This cost is measured in Phase 1.
- SQLite allows one writer at a time. Writes are serialized per collection. This is acceptable for version 1.
- Metadata filters on large collections can need JSON indexes. Phase 2 measures this.

## Alternatives considered

- **Write SQLite only at flush, keyed by row.** No database write per upsert, but the memtable then needs its own keyword index, and the two indexes have different statistics (ADR-0006). Rejected.
- **Parquet for metadata.** Good columnar reads, but a large dependency and no transactions for the manifest. Rejected for version 1.
- **PostgreSQL.** Better concurrency, but it needs a server. Deferred.
- **An embedded key-value store.** Simpler, but no SQL filters and no full-text search. Rejected.

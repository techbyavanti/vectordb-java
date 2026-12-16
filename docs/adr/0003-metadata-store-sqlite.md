# ADR-0003: Metadata store is SQLite (through JDBC)

Status: Accepted
Date: 2026-12-07

## Context

Each record has an ID, metadata, and optional text. The store must find records by ID, filter by metadata, and run keyword search. By default, it must run without a separate server.

## Open-source design compared

Chroma (GitHub `chroma-core/chroma`, `chromadb/migrations/metadb`) keeps vector-record metadata in SQLite. Its schema, read on 2026-12-06:

- `embeddings` table: one row per record per segment, with a sequence number.
- `embedding_metadata` table: one row per metadata key, with typed columns (`string_value`, `int_value`, `float_value`, `bool_value`) and one partial index per type. Filters run in SQL. Only scalar values are supported.
- An FTS5 table over string values. A later migration changed its tokenizer to trigram.
- Numbered migration files. One migration converts the sequence number from an 8-byte `BLOB` to `INTEGER`.

What this project takes from it: numbered schema migrations and sequence numbers as `INTEGER` from the start. Its SQL filter tables are not used (decision 7).

## Decision

1. **Driver:** `org.xerial:sqlite-jdbc`. The core code imports only `java.sql`; the driver is loaded through JDBC. A test checks that the driver has FTS5 with `bm25()` and the JSON functions.
2. **One database file per collection:** `collection.db`. It holds the collection settings (dimension, metric, and storage are fixed, and an open with other values is refused; `wal_durability` records the durability of the last open, for recovery), the records table, the manifest tables `manifest` and `segments` (ADR-0001 decision 7), and the FTS5 keyword index `records_fts` with its triggers (ADR-0006).
3. **Sync rule:** `journal_mode=WAL` and `fullfsync=ON`. On macOS, a plain `fsync` does not flush the drive cache; `fullfsync` makes SQLite use `F_FULLFSYNC`, as `FileChannel.force` already does (ADR-0001). It has no effect on Linux.
   - Commit points use `synchronous=FULL`: the schema migration, the settings, and the manifest transaction (ADR-0001 decision 7). Such a commit survives a power loss, and so does every earlier transaction, because the sync covers the whole SQLite WAL.
   - Records-table batches use `synchronous=NORMAL`: no sync of their own. A power loss can roll back the last ones, and the WAL replay at open writes them again (decision 6). The next commit point makes them durable, before the old WAL files are deleted.
   - SQLite refuses to change `synchronous` inside a transaction, so a commit point sets it with auto-commit on, before its transaction starts, and sets `NORMAL` again after the commit or the rollback. If that reset fails after a successful commit, the error says that the commit succeeded; it is not rolled back or reported as a failed commit.
   - Measured on an Apple M5: a commit point costs 4.0 ms, a records-table batch 0.13 ms. With `synchronous=FULL` and `fullfsync` off, a commit cost about 0.02 ms more than `NORMAL`, so the drive cache was not flushed.
4. **Schema version:** `PRAGMA user_version`, now 2. Code applies numbered migrations in one transaction at open. Version 1 creates the settings, records, and manifest tables; version 2 adds the keyword index and indexes existing text. A database with a newer version than the code supports does not open.
5. **Records table:**

   | Column | Type | Content |
   |---|---|---|
   | `key` | `INTEGER PRIMARY KEY` | Stable integer key, kept on update. The FTS5 index uses it as its row ID. |
   | `id` | `TEXT NOT NULL UNIQUE` | Record ID |
   | `seq` | `INTEGER NOT NULL` | Sequence number of the newest version |
   | `deleted` | `INTEGER NOT NULL` | 1 when the newest version is a delete. The row stays until the flush that commits its tombstone. |
   | `metadata` | `BLOB NOT NULL` | Metadata in the binary encoding that keeps Java value types (`Integer` stays `Integer`), the same encoding as the WAL |
   | `text` | `TEXT` | Optional text (P13) |
   | `segment`, `seg_row`, `seg_seq` | `INTEGER` | Location and sequence number of the newest flushed version. All empty until the first flush of the ID. |

   The newest version is in a segment when `seg_seq = seq`. When `seg_seq < seq`, the segment row is a pending tombstone (ADR-0001 decision 2). Partial indexes find records by location, the pending tombstones (`WHERE seg_seq < seq`), and the deleted rows to remove at flush.
6. **Write rules:**
   - The records table is never ahead of the durable WAL. A batch is written to the records table only after the `force` of its WAL frame.
   - One transaction per drain (ADR-0001 decision 1): with durability "per request", one batch; with "per interval", all batches since the last drain. The transaction is all or nothing.
   - An upsert or a delete changes a row only when its sequence number is higher than the stored one. Neither changes the flushed location. A full, in-order replay of the WAL therefore gives the same table, however much of it was already applied.
   - A flush or a compaction writes the record locations in the manifest transaction. A location applies only when the stored flushed version is not newer. The same transaction removes the deleted rows at or below the new flushed sequence number.
7. **Metadata filters:** search evaluates filters in Java, per segment row. For indexed fields, each segment has an in-memory metadata index that gives the matching rows (ADR-0004 decision 7). SQL filters are not used: search works on segment rows, so a SQL result would need a join from record IDs to segment rows for each query, and a typed key-value table would add one row per metadata key to every write.
8. **Native access:** the driver loads a native library. JDK 24 and later warn about this unless the JVM runs with `--enable-native-access=ALL-UNNAMED`. Tests run with this flag. Applications that use the core must set it.

## Consequences

- Each drain causes one SQLite transaction without a sync (0.13 ms measured). A write with durability "per request" therefore costs one full sync, the WAL `force`, not two.
- The metadata column is not readable by SQL. Filters use the metadata in the segment files and the segment metadata index (decision 7).
- SQLite allows one writer at a time. Writes are serialized per collection. This is acceptable for version 1.
- Vectors stay out of SQLite (ADR-0001). The location links each record to its vector.

## Alternatives considered

- **Metadata as JSON text.** Readable by SQL, but JSON has one number type, so `Integer` and `Long`, or `Float` and `Double`, come back as a different type after recovery, and `Filters.equal` then gives a different result. Rejected for the stored copy.
- **`synchronous=FULL` for every transaction.** Simple, but with `fullfsync=ON` each "per request" write would cost two full syncs (WAL and SQLite), about 8 ms. Records-table batches can be written again from the WAL, so their sync adds nothing. Rejected.
- **`synchronous=FULL` with `fullfsync` off (the SQLite default).** On macOS, a manifest commit could then be lost in a power loss after the old WAL files are deleted. Rejected.
- **Write SQLite before the WAL force.** In "per interval" mode, the records table could then hold a write that the WAL lost in a crash. Rejected (decision 6).
- **Clear the location on upsert and remove the row on delete.** Simpler rows, but after a crash, recovery cannot find the segment row that holds the old version, and the old version comes back. Rejected (decision 5).
- **Write SQLite only at flush, keyed by row.** No database write per upsert, but the memtable then needs its own keyword index, and the two indexes have different statistics (ADR-0006). Rejected.
- **Parquet for metadata.** Good columnar reads, but a large dependency and no transactions for the manifest. Rejected for version 1.
- **PostgreSQL.** Better concurrency, but it needs a server. Deferred.
- **An embedded key-value store.** Simpler, but no SQL filters and no full-text search. Rejected.

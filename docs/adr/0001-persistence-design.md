# ADR-0001: Persistence design

Status: Accepted
Date: 2026-12-04

## Context

The store holds vectors, metadata, and optional text. It must survive crashes. Inserts, updates, and deletes must not rewrite the whole collection. All vectors must not have to fit in memory. Searches must run while writes, flushes, and compactions occur.

## Decision

1. **Write-ahead log (WAL)**
   - The WAL is an append-only binary file. Each record has a length, a CRC32C checksum, a sequence number, and a payload.
   - The writer appends a batch, then calls `FileChannel.force` one time for the batch (group commit).
   - Durability setting: per request (default) or per interval.
   - On replay, a torn or bad-checksum last record is dropped. A bad record before the last record stops the open with an error.
2. **Records table**
   - Metadata, text, sequence number, and location of each record are in SQLite, keyed by record ID (ADR-0003).
   - The writer writes these rows at upsert, in one transaction per batch, after the WAL append.
   - WAL replay writes the same rows again. The result is the same (idempotent).
3. **Memtable**
   - Accepted writes go to an in-memory memtable with float32 vectors.
   - At 10,000 records (default), the memtable flushes to a new immutable segment.
4. **Segments**
   - A segment is a set of files: vectors (float32, and int8 codes when quantized, ADR-0005), row IDs, and sequence numbers.
   - Segment files are never changed after they are written.
5. **Tombstones**
   - Each segment has generation-numbered tombstone files (`seg_N.del_G`).
   - A delete or an update of a row in a segment writes a new generation. The manifest names the live generation.
6. **Updates across segments**
   - The record with the highest sequence number for an ID wins.
   - An upsert or delete of an ID in a flushed segment adds a pending tombstone. The next flush commits it.
   - At search time, the memtable hides segment rows that have the same ID.
7. **Manifest and commit point**
   - A SQLite table holds the active segments, the live tombstone generations, the last flushed sequence number, and the generation of each collection.
   - The manifest transaction is the only commit point for a flush or a compaction. The same transaction sets the record locations (segment, row).
8. **Reads**
   - Vector files are mapped with `FileChannel.map`, read-only, in chunks of at most 2^30 bytes (ADR-0007).
   - Search scores each segment in place. Tombstones and filters are applied as masks. Vectors are not copied.
9. **Concurrency**
   - Each collection has one writer thread.
   - A search takes a reference-counted snapshot: the segment list, the tombstone generations, and a frozen memtable view.
   - A flush freezes the memtable and starts a new memtable.
   - A file is deleted only after the last snapshot that uses it is released.
10. **Compaction**
    - A size-tiered policy selects some small segments.
    - Compaction writes one new segment without the tombstoned rows, then commits the manifest.
    - Segments that are not selected are not rewritten.
11. **Recovery**
    - On open: read the manifest, delete segment files that the manifest does not list, and replay the WAL records whose sequence number is higher than the last flushed sequence number.

## Consequences

- A write costs time proportional to its batch size, plus an occasional flush. It does not cost time proportional to the collection size.
- Write throughput depends on the batch size, because each batch has one `force`. Benchmarks report batch sizes 1, 100, and 1,000.
- A delete costs constant time. Compaction reclaims its space.
- A compaction costs time proportional to its selected segments.
- These crash points each need a crash test: during a flush, during a compaction, after the manifest commit but before WAL truncation, and between the WAL append and the records-table write.
- Search visits every segment. The compaction policy must keep the number of segments small.
- Object storage is out of scope. Segment files use local paths, so object storage can be added later without a change to the file format.

## Alternatives considered

- **One snapshot, rewritten at each checkpoint.** Simple, but the write cost grows with the collection size. Rejected.
- **One file per record.** Too many files for large collections. Rejected.
- **A columnar format (for example, Parquet) for vectors.** Random reads by row are slower than memory-mapped flat arrays. Rejected for vectors.
- **A JSON-lines WAL with one `force` per record.** Without a checksum, a torn record and a corrupt record look the same. One `force` per record limits throughput to the disk sync rate. Rejected.
- **Tombstone bitmaps changed in place.** Not crash-safe. Rejected.

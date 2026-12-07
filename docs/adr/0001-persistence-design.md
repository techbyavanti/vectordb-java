# ADR-0001: Persistence design

Status: Accepted
Date: 2026-12-05

## Context

The store holds vectors, metadata, and optional text. It must survive crashes. Inserts, updates, and deletes must not rewrite the whole collection. All vectors must not have to fit in memory. Searches must run while writes, flushes, and compactions occur.

## Open-source designs compared

Sources read on GitHub on 2026-12-05: LevelDB `doc/log_format.md` and `doc/impl.md`; RocksDB `db/log_format.h`; Lucene `SegmentInfos`, `Lucene90LiveDocsFormat`, `IndexFileDeleter`, and `TieredMergePolicy`.

| Problem | LevelDB / RocksDB | Lucene | This project |
|---|---|---|---|
| Log record framing | 32 KB blocks. Record header: CRC32C (type and data), 2-byte length, type. Large records are split into fragments. | No write-ahead log in the library. | One frame per write batch. Header with its own CRC32C, then payload with a CRC32C. No blocks (see 1). |
| Corrupt log record | RocksDB has four recovery modes. Default: point-in-time recovery (stop at the first bad record). | Not applicable. | Drop a torn last record only. Any other bad record stops the open (like RocksDB `kTolerateCorruptedTailRecords`). |
| Old log data | One log file per memtable. The whole file is deleted after the flush is committed. | Not applicable. | Same: one WAL file per memtable, deleted after the flush commit. The WAL is never truncated. |
| Commit point | `MANIFEST` log of file changes, and `CURRENT` names the live manifest. | `segments_N`: the file with the highest generation is the commit. It lists segments and the deletes generation of each. | One SQLite transaction (records locations, segments, tombstone generations, last flushed sequence number). |
| Durability of new files | Files are synced, and the directory is synced, before the manifest records them. | `IndexWriter.commit` syncs each new file, then writes and syncs `segments_N`. | Each new file and the directory are forced before the manifest transaction. |
| File integrity | Block checksums in table files. | Every file has a header (codec name, version, segment ID) and a footer with a CRC32 checksum. | Every segment and tombstone file has a header (magic, format version, segment ID) and a CRC32C footer. |
| Deletes in immutable files | Tombstone entries, removed at compaction. | Live-docs bitset per segment in `_N_G.liv`. A new delete writes generation G+1. The commit names the live generation. | Same as Lucene: deleted-rows bitset in `seg_N.del_G`. |
| File removal | `RemoveObsoleteFiles` after compaction and recovery. | `IndexFileDeleter` counts references per file. A file is deleted when no commit or open reader uses it. | Reference count per file, held by snapshots. Recovery deletes files that the manifest does not list. |
| Compaction | Leveled (RocksDB also offers universal, which is size-tiered). | `TieredMergePolicy`: about 8 segments per tier, 16 MB floor size, merges segments with more than 20% deleted rows sooner. | Size-tiered, after Lucene: about 8 segments of similar size per tier, and a segment with more than 20% deleted rows is selected earlier. |

## Decision

1. **Write-ahead log (WAL)**
   - Append-only binary files. One file per memtable: `wal_<first sequence number>.log`.
   - One frame per write batch. A batch is atomic: all of its records replay, or none.
   - Frame: a 24-byte header, then the payload, then a 4-byte payload CRC32C. The header has a magic number, the payload length, the first sequence number, the operation count, and a CRC32C of the header fields. Sequence numbers must increase from frame to frame; replay checks this without decoding the payload.
   - Each record in a batch gets one sequence number, from the first sequence number of the frame up.
   - The writer appends a batch and then calls `FileChannel.force` one time for the batch (group commit).
   - Durability setting: per request (default) or per interval.
   - The header CRC protects the length. Without it, a corrupt length can make a mid-file frame look like a torn tail, and replay would then drop the valid frames after it in silence. LevelDB limits this damage with 32 KB blocks; a header CRC detects it directly, without blocks or fragments.
   - Replay rule: the last frame is torn when its header is incomplete, or its payload ends past the end of the file, or its payload CRC fails and it ends exactly at the end of the file. A torn last frame is dropped, and the file is truncated to the last good frame. Any other bad frame stops the open with an error. Frames above a maximum size (64 MiB) are corrupt.
2. **Records table**
   - Metadata, text, sequence number, and location of each record are in SQLite, keyed by record ID (ADR-0003).
   - The records table is never ahead of the durable WAL: a batch is written to it, in one transaction, only after the `force` of its WAL frame. In "per interval" mode, waiting batches are written together after the next `force`.
   - WAL replay writes the same rows again. The result is the same (idempotent): an upsert or a delete changes a row only when its sequence number is higher than the stored one.
   - Each row also keeps the location of the newest *flushed* version of its ID: segment, row, and that version's sequence number (`seg_seq`). An upsert or a delete does not clear it. A delete keeps a marked row until the flush that commits its tombstone.
   - So a row with `seg_seq < seq` names a pending tombstone, and the pending tombstones can always be rebuilt from the records table with one query, also after a crash. If an upsert cleared the location or a delete removed the row, recovery could not find the old segment row, and an old version would come back.
3. **Memtable**
   - Accepted writes go to an in-memory memtable with float32 vectors.
   - At 10,000 records (default), the memtable is frozen, a new memtable and a new WAL file start, and the frozen memtable flushes to a new immutable segment.
4. **Segments**
   - A segment is one file, `seg_<id>.seg`: a header, then float32 vectors starting at byte 4096 (aligned as in Lucene, so a vector does not cross a page more than it must), squared norms, sequence numbers, record IDs, and metadata (the same type-preserving encoding as the WAL). Int8 codes, when quantized (ADR-0005), are a second file.
   - Each file has a header (magic, format version, segment ID) and a footer with a CRC32C of all earlier bytes, as in Lucene `CodecUtil`. The whole file is checked when the segment opens.
   - Metadata is in the segment so that a filter reads it in place, without a SQLite query per row. The records table keeps its own copy for lookups by ID and for the keyword index.
   - Segment files are never changed after they are written.
5. **Tombstones**
   - Each segment has generation-numbered tombstone files (`seg_N.del_G`): a bitset of deleted rows, with a header and a CRC32C footer.
   - A delete or an update of a row in a segment writes a new generation. The manifest names the live generation.
6. **Updates across segments**
   - The record with the highest sequence number for an ID wins.
   - An upsert or delete of an ID in a flushed segment adds a pending tombstone for that segment row (decision 2). The next flush commits it as a new deleted-rows generation.
   - Search skips pending tombstones as a row mask per segment, so the old version is hidden at once. Search does not compare IDs per row.
7. **Manifest and commit point**
   - Two SQLite tables in `collection.db` hold the manifest: `manifest` (one row: generation, last flushed sequence number, next free segment ID) and `segments` (one row per live segment: ID, rows, live tombstone generation, deleted rows).
   - Segment IDs are never used again, so a file name always means one file content.
   - The commit checks the change against the current manifest (no reused ID, no unknown segment, tombstone generations only go up), and it refuses to remove a segment that a record still points to. A refused commit changes nothing.
   - Before the manifest transaction, every new file and the collection directory are forced to disk.
   - The manifest transaction is the only commit point for a flush or a compaction. The same transaction sets the record locations (segment, row).
   - SQLite runs with `journal_mode=WAL` and `synchronous=FULL`, so that a committed transaction survives a power loss.
8. **Reads**
   - Segment files are mapped read-only with `FileChannel.map` into a `MemorySegment` (Foreign Function and Memory API), as Lucene `MMapDirectory` does. One mapping can be larger than 2 GiB, so no chunking is needed. Scoring from the mapping costs the same as scoring a heap array (`benchmarks/reports/segment-scan.md`).
   - Search scores each segment in place. Tombstones and filters are applied as masks. Vectors are not copied.
9. **Concurrency**
   - One writer at a time per collection: a writer lock serializes writes, flushes, compactions, and every use of the SQLite connection.
   - A search does not take the writer lock. It takes a short read lock to score the memtable (at most `memtableLimit` IDs) and to acquire the current snapshot. A snapshot is immutable: the segment list, with the deleted rows and the pending tombstones of each segment.
   - A writer changes the memtable and publishes a new snapshot under the matching write lock. So the memtable and the pending tombstones that a search sees always match: a search never sees both the old and the new version of an ID.
   - The memtable is frozen during a flush because only the writer changes it, and the writer holds its lock for the whole flush. Searches go on with the old snapshot until the commit publishes the new one.
   - Each mapped segment has a reference count. A segment that a compaction removes is unmapped, and its file deleted, only after the last snapshot that uses it is released. Deleted-rows files are read into memory, so an old generation file is deleted at the commit.
10. **Compaction**
    - Size-tiered, after Lucene `TieredMergePolicy`. The live rows of a segment (rows minus deleted rows) set its tier. Tier 0 holds segments below `floor * 8` live rows, and each next tier is 8 times larger. The floor is the memtable limit; a smaller segment counts as floor size.
    - When a tier holds 8 segments (`segmentsPerTier`) or more, its 8 smallest segments merge into one. The lowest such tier goes first. So a large segment is not rewritten with small flushes.
    - Otherwise, a segment with more than 20% deleted rows is rewritten alone, without its deleted rows.
    - Compaction runs after each flush until no merge is due, and on request.
    - Compaction writes one new segment without the committed deleted rows, forces it and the directory, then commits the manifest: new segment, removed inputs, and moved record locations. After the commit, the input files are deleted.
    - A row with a pending tombstone (decision 2) is copied. Its records-table location moves with it, so the pending tombstone is rebuilt on the new row. If it were dropped instead, its ID would point to a removed segment, and the manifest commit refuses that.
    - Segments that are not selected are not rewritten. A test counts the files written.
11. **Recovery**
    - On open: read the manifest, delete segment and tombstone files that the manifest does not list, and open the listed segments. Then replay the WAL files in order, applying the frames above the last flushed sequence number. Delete the WAL files whose records are all at or below it. Rebuild the pending tombstones from the records table (decision 2). New writes go to a new WAL file; an old file is never appended to.

## Consequences

- A write costs time proportional to its batch size, plus an occasional flush. It does not cost time proportional to the collection size.
- Write throughput depends on the batch size, because each batch has one `force`. Benchmarks report batch sizes 1, 100, and 1,000.
- A delete costs constant time. Compaction reclaims its space.
- A compaction costs time proportional to its selected segments.
- These crash points each need a crash test: during a flush, during a compaction, after the manifest commit but before the old WAL file is deleted, and between the WAL `force` and the records-table write. The tests use a fault-injection hook at each named point: the hook throws, the collection closes its files without writing anything new (SQLite rolls back the open transaction), and a reopen must return every acknowledged write, with no lost delete and no left-over file.
- A crash during a WAL append loses only the batch that was not yet acknowledged.
- Search visits every segment. The compaction policy must keep the number of segments small.
- Object storage is out of scope. Segment files use local paths, so object storage can be added later without a change to the file format.

## Alternatives considered

- **LevelDB block framing (32 KB blocks, fragments).** It allows resync after corruption. This store stops at mid-file corruption, so resync is not needed, and a header CRC detects a corrupt length without fragments. Rejected.
- **Truncate one WAL file after each flush.** A crash during truncation is a new failure case. Deleting whole files is simpler. Rejected.
- **A manifest log with a `CURRENT` file (LevelDB) or `segments_N` files (Lucene).** Both work. SQLite already holds the records table, and one SQLite transaction updates the segments and the record locations together. Rejected.
- **One snapshot, rewritten at each checkpoint.** Simple, but the write cost grows with the collection size. Rejected.
- **One file per record.** Too many files for large collections. Rejected.
- **A columnar format (for example, Parquet) for vectors.** Random reads by row are slower than memory-mapped flat arrays. Rejected for vectors.
- **A JSON-lines WAL with one `force` per record.** Without a checksum, a torn record and a corrupt record look the same. One `force` per record limits throughput to the disk sync rate. Rejected.
- **Tombstone bitmaps changed in place.** Not crash-safe. Rejected.

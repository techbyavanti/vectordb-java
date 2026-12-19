# ADR-0001: Persistence design

Status: Accepted
Date: 2026-12-07

## Context

The store holds vectors, metadata, and optional text. It must survive crashes. Inserts, updates, and deletes must not rewrite the whole collection. All vectors must not have to fit in memory. Searches must run while writes, flushes, and compactions occur.

## Open-source designs compared

Sources read on GitHub on 2026-12-05: LevelDB `doc/log_format.md` and `doc/impl.md`; RocksDB `db/log_format.h`; Lucene `SegmentInfos`, `Lucene90LiveDocsFormat`, `IndexFileDeleter`, and `TieredMergePolicy`. For the durability modes, read on 2026-12-07: the Elasticsearch translog settings, the PostgreSQL "Asynchronous Commit" chapter, the RocksDB WAL recovery modes, OpenJDK JDK-8080589, and the SQLite `fullfsync` pragma. For background compaction, read on 2026-12-08: Lucene `IndexWriter` (`mergingSegments`, `commitMergedDeletesAndUpdates`).

| Problem | LevelDB / RocksDB | Lucene | This project |
|---|---|---|---|
| Log record framing | 32 KB blocks. Record header: CRC32C (type and data), 2-byte length, type. Large records are split into fragments. | No write-ahead log in the library. | One frame per write batch. Header with its own CRC32C, then payload with a CRC32C. No blocks (see 1). |
| Corrupt log record | RocksDB has four recovery modes. Default: point-in-time recovery (stop at the first bad record). | Not applicable. | Drop a torn last record only. Any other bad record stops the open (like RocksDB `kTolerateCorruptedTailRecords`). Exception: point-in-time recovery for the newest WAL file after a "per interval" open (decision 1). |
| Old log data | One log file per memtable. The whole file is deleted after the flush is committed. | Not applicable. | Same: one WAL file per memtable, deleted after the flush commit. The WAL is never truncated. |
| Commit point | `MANIFEST` log of file changes, and `CURRENT` names the live manifest. | `segments_N`: the file with the highest generation is the commit. It lists segments and the deletes generation of each. | One SQLite transaction (records locations, segments, tombstone generations, last flushed sequence number). |
| Durability of new files | Files are synced, and the directory is synced, before the manifest records them. | `IndexWriter.commit` syncs each new file, then writes and syncs `segments_N`. | Each new file and the directory are forced before the manifest transaction. |
| File integrity | Block checksums in table files. | Every file has a header (codec name, version, segment ID) and a footer with a CRC32 checksum. | Every segment and tombstone file has a header (magic, format version, segment ID) and a CRC32C footer. |
| Deletes in immutable files | Tombstone entries, removed at compaction. | Live-docs bitset per segment in `_N_G.liv`. A new delete writes generation G+1. The commit names the live generation. | Same as Lucene: deleted-rows bitset in `seg_N.del_G`. |
| File removal | `RemoveObsoleteFiles` after compaction and recovery. | `IndexFileDeleter` counts references per file. A file is deleted when no commit or open reader uses it. | Reference count per file, held by snapshots. Recovery deletes files that the manifest does not list. |
| Compaction | Leveled (RocksDB also offers universal, which is size-tiered). | `TieredMergePolicy`: about 8 segments per tier, 16 MB floor size, merges segments with more than 20% deleted rows sooner. | Size-tiered, after Lucene: about 8 segments of similar size per tier, and a segment with more than 20% deleted rows is selected earlier. |
| Merges during writes | Background compaction threads. | Merge threads (`ConcurrentMergeScheduler`). A merging segment is in `mergingSegments`, so no other merge selects it. Deletes made during the merge are carried into the merged segment through document maps (`commitMergedDeletesAndUpdates`). | Same as Lucene: one merge thread; merging segments are excluded from selection; deletes made during the merge are carried through row maps. |

Durability modes:

| Project | Per request | Per interval | Loss after a crash in the interval mode |
|---|---|---|---|
| Elasticsearch | `index.translog.durability: request` (default): the translog is synced before the write is acknowledged | `async`: synced every `sync_interval` (default 5 s, at least 100 ms) | The writes since the last sync |
| PostgreSQL | `synchronous_commit = on` (default) | `off`: the WAL writer flushes every `wal_writer_delay` (default 200 ms) | Up to 3 times `wal_writer_delay`; "data loss, not data corruption" |
| RocksDB | `WriteOptions.sync = true` | `sync = false`, with `FlushWAL` or `SyncWAL` on request | Unsynced writes; recovery mode `kPointInTimeRecovery` stops at the first bad record |
| This project | `Durability.REQUEST` (default) | `Durability.INTERVAL`: a background drain every `syncInterval` (default 200 ms, as PostgreSQL) | The writes from the first lost frame on; never a later write without an earlier one |

Sync on macOS: a plain `fsync` does not flush the drive cache. Since JDK 9, `FileChannel.force` uses `fcntl(F_FULLFSYNC)` (JDK-8080589). SQLite uses `F_FULLFSYNC` only with `PRAGMA fullfsync=ON` (default off).

## Decision

1. **Write-ahead log (WAL)**
   - Append-only binary files. One file per memtable: `wal_<first sequence number>.log`.
   - One frame per write batch. A batch is atomic: all of its records replay, or none.
   - Frame: a 24-byte header, then the payload, then a 4-byte payload CRC32C. The header has a magic number, the payload length, the first sequence number, the operation count, and a CRC32C of the header fields. Sequence numbers must increase from frame to frame; replay checks this without decoding the payload.
   - Each record in a batch gets one sequence number, from the first sequence number of the frame up.
   - Group commit and drain. A write appends its frame to the WAL and adds the batch to a list of undrained batches. A drain calls `FileChannel.force` one time for all undrained batches, then writes them to the records table in one transaction and to the memtable.
   - Durability setting, per open (`CollectionOptions.durability`):
     - `REQUEST` (default): each write drains before it returns. An acknowledged write is durable and visible to search.
     - `INTERVAL`: a write returns after its append. A background thread drains every `syncInterval` (default 200 ms). A crash or a power loss can lose the writes of the last interval. Search sees a write after the next drain. `get` and `delete` look up the newest undrained operation of the ID first (an in-memory map), so they see every earlier write without a `force`. `size`, flushes, compactions, and close drain first. A write drains when the undrained operations reach the memtable limit, which bounds their memory; the memtable flushes only when its distinct IDs reach the limit, as in `REQUEST` mode.
   - Writes are applied to the memtable only in a drain, together with their records-table rows. To apply them at once, the pending tombstones would be needed at once, and they come from the records table (decision 2). Without them, a search could see both the old and the new version of an ID.
   - The header CRC protects the length. Without it, a corrupt length can make a mid-file frame look like a torn tail, and replay would then drop the valid frames after it in silence. LevelDB limits this damage with 32 KB blocks; a header CRC detects it directly, without blocks or fragments.
   - Replay rule: the last frame is torn when its header is incomplete, or its payload ends past the end of the file, or its payload CRC fails and it ends exactly at the end of the file. A torn last frame is dropped, and the file is truncated to the last good frame. Any other bad frame stops the open with an error. Frames above a maximum size (64 MiB) are corrupt.
   - Point-in-time replay. After a crash in `INTERVAL` mode, any page written after the last `force` can be missing, in any order, so a bad frame can have good frames after it. The durability of each open is stored in the settings table (`wal_durability`) before the first append. When the stored value is `INTERVAL`, the newest WAL file replays in point-in-time mode: replay stops before the first bad frame, and the file is truncated there and forced. Only the newest file can have an unforced tail, because a flush drains before it starts a new WAL file. All other files, and all files after a `REQUEST` open, use the strict rule above, so corruption of acknowledged data stops the open.
   - Point-in-time replay may drop only frames that were never forced. A drained frame was forced before its records-table write, so after the replay the highest sequence number in the records table must not be above the last replayed one. If it is, a forced frame is missing or corrupt, and the open fails.
2. **Records table**
   - Metadata, text, sequence number, and location of each record are in SQLite, keyed by record ID (ADR-0003).
   - The records table is never ahead of the durable WAL: a batch is written to it only after the `force` of its WAL frame. A drain writes all its batches in one transaction.
   - WAL replay writes the same rows again. The result is the same (idempotent): an upsert or a delete changes a row only when its sequence number is higher than the stored one.
   - Each row also keeps the location of the newest *flushed* version of its ID: segment, row, and that version's sequence number (`seg_seq`). An upsert or a delete does not clear it. A delete keeps a marked row until the flush that commits its tombstone.
   - So a row with `seg_seq < seq` names a pending tombstone, and the pending tombstones can always be rebuilt from the records table with one query, also after a crash. If an upsert cleared the location or a delete removed the row, recovery could not find the old segment row, and an old version would come back.
3. **Memtable**
   - Accepted writes go to an in-memory memtable with float32 vectors.
   - At 10,000 records (default), the memtable is frozen, a new memtable and a new WAL file start, and the frozen memtable flushes to a new immutable segment.
4. **Segments**
   - A segment is one file, `seg_<id>.seg`: a header, then float32 vectors starting at byte 4096 (aligned as in Lucene, so a vector does not cross a page more than it must), squared norms, sequence numbers, record IDs, and metadata (the same type-preserving encoding as the WAL). With int8 storage (ADR-0005), the same file also holds the int8 codes and their per-dimension ranges, and a segment with an index holds its HNSW graph or its IVF lists (ADR-0004), so a flush or a compaction still writes one file. An IVF segment stores its rows in list order; the merge maps the record locations and the carried deletes to those rows.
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
   - The manifest transaction uses `synchronous=FULL` with `fullfsync=ON`, so it survives a power loss also on macOS (ADR-0003 decision 3). Records-table batches do not sync on their own; the WAL replays them.
8. **Reads**
   - Segment files are mapped read-only with `FileChannel.map` into a `MemorySegment` (Foreign Function and Memory API), as Lucene `MMapDirectory` does. One mapping can be larger than 2 GiB, so no chunking is needed. Scoring from the mapping costs the same as scoring a heap array (`benchmarks/reports/segment-scan.md`).
   - Search scores each segment in place. Tombstones and filters are applied as masks. Vectors are not copied.
9. **Concurrency**
   - One writer at a time per collection: a writer lock serializes writes, flushes, the plan and commit of each compaction (decision 10), and every use of the writer's SQLite connection. Keyword search uses separate read-only connections (ADR-0006).
   - A search does not take the writer lock. It takes a short read lock to score the memtable (at most `memtableLimit` IDs) and to acquire the current snapshot. A snapshot is immutable: the segment list, with the deleted rows and the pending tombstones of each segment.
   - A writer changes the memtable and publishes a new snapshot under the matching write lock. So the memtable and the pending tombstones that a search sees always match: a search never sees both the old and the new version of an ID.
   - The memtable is frozen during a flush because only the writer changes it, and the writer holds its lock for the whole flush. Searches go on with the old snapshot until the commit publishes the new one.
   - Each mapped segment has a reference count. A segment that a compaction removes is unmapped, and its file deleted, only after the last snapshot that uses it is released. Deleted-rows files are read into memory, so an old generation file is deleted at the commit.
10. **Compaction**
    - Size-tiered, after Lucene `TieredMergePolicy`. The live rows of a segment (rows minus deleted rows) set its tier. Tier 0 holds segments below `floor * 8` live rows, and each next tier is 8 times larger. The floor is the memtable limit; a smaller segment counts as floor size.
    - When a tier holds 8 segments (`segmentsPerTier`) or more, its 8 smallest segments merge into one. The lowest such tier goes first. So a large segment is not rewritten with small flushes.
    - Otherwise, a segment with more than 20% deleted rows is rewritten alone, without its deleted rows.
    - A flush that makes a merge due starts it. `compact()` runs every due merge before it returns.
    - A merge has three phases. (1) Under the writer lock: select segments that no running merge uses, keep their views (with their committed deleted rows at that moment), and reserve a segment ID in memory. (2) Without a lock (`Compaction.BACKGROUND`, the default, on one merge thread): copy the live rows, build the graph, write and force the new segment, and keep a map from input rows to new rows. (3) Under the writer lock: map the input rows deleted since phase 1 to new rows and write them as generation 1 of the new segment's deleted rows, force the directory, then commit the manifest: new segment, removed inputs, and moved record locations. After the commit, the input files are deleted. With `Compaction.INLINE`, the flush runs all three phases under the writer lock; tests use it for a deterministic layout.
    - Writes, flushes, and searches go on during phase 2. The commit moves a record only when its records-table row still points to the exact input row that the merge copied (`RecordMove`: from segment and row, to segment and row), as Lucene maps document IDs. A record that was updated, deleted, or deleted and written again during the merge keeps its own location. A guard on sequence numbers alone is not enough: a record that was deleted, purged, and written again has no location, and such a guard bound it to its old, deleted row (lesson L26).
    - Segment IDs are reserved in memory, so a merge can commit an ID below the manifest's next ID. The manifest refuses only an ID that is live. An ID that never commits leaves only a file, and recovery deletes files that the manifest does not list.
    - Measured on SIFT-1M (`benchmarks/reports/write-stall.md`, 1,000 upserts of 1,000 records, same run): with inline compaction the longest upsert waited 380.8 s and the p99 was 18.8 s; with background compaction the longest wait was 0.55 s and the p99 0.11 s. All upserts returned after 29.9 s instead of 628 s; the total work with the final compaction is about the same (602 s), and recall@10 is the same (0.98 at `efSearch` 80).
    - `close()` cancels a running merge (the graph build checks a flag every 1,024 nodes) and does not commit it. A failed background merge makes the collection unusable until it is opened again, as a failed drain does.
    - A row with a pending tombstone (decision 2) is copied. Its records-table location moves with it, so the pending tombstone is rebuilt on the new row. If it were dropped instead, its ID would point to a removed segment, and the manifest commit refuses that.
    - Segments that are not selected are not rewritten. A test counts the files written.
11. **Recovery**
    - On open: read the manifest, delete segment and tombstone files that the manifest does not list, and open the listed segments. Then replay the WAL files in order, applying the frames above the last flushed sequence number. Delete the WAL files whose records are all at or below it, and WAL files with no frames (an open without writes leaves one; the next WAL file of this open gets the same name). Rebuild the pending tombstones from the records table (decision 2). New writes go to a new WAL file; an old file is never appended to.

## Consequences

- A write costs time proportional to its batch size, plus an occasional flush. It does not cost time proportional to the collection size.
- Write throughput depends on the batch size and the durability mode (`benchmarks/reports/write-throughput.md`, 20,000 records of dimension 128 on an Apple M5). One `force` costs 3.8 ms there. `REQUEST`: 258 records/s with batch size 1, 17,974 with 100, and 72,394 with 1,000. `INTERVAL`: 82,047, 95,595, and 95,432 records/s; an upsert call of one record takes 1.5 µs (p50).
- With `INTERVAL`, an acknowledged write can be lost, and search sees a write up to one interval later. Tests: a write is visible to `get` at once and to search after a drain; a background drain runs with no call; after a byte change in the middle of a copied WAL (a lost page), recovery keeps exactly the writes before that frame, and the next open in `REQUEST` mode replays the truncated file; a byte change in a drained frame fails the open; and repeated updates of a few IDs drain but do not flush.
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
- **`INTERVAL` writes applied to the memtable at once.** Search would see them at once (as PostgreSQL does), but the pending tombstones come from the records table, which must wait for the `force`. Search would then see both versions of an updated ID. Rejected.
- **Point-in-time replay for all files.** Simpler, but in `REQUEST` mode a corrupt frame in the middle would drop acknowledged writes in silence. Rejected.
- **The durability mode in each WAL frame or file header.** A format change. The settings row is enough, because only the newest WAL file can have an unforced tail. Rejected.

# Write throughput with group commit

Generated: 2026-12-07T16:15:23.675147Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 4096
- jvm_args: [-Xmx4g, --enable-native-access=ALL-UNNAMED]

## Parameters

- records per run: 20000
- dim: 128
- metric: DOT
- memtable limit: 10000
- sync interval (INTERVAL): 200 ms

## Results

| durability | batch size | records/s | batches/s | batch p50 ms | batch p99 ms | total s |
|---|---|---|---|---|---|---|
| REQUEST | 1 | 257.5213 | 257.5213 | 3.9666 | 5.3313 | 77.6635 |
| REQUEST | 100 | 17973.7825 | 179.7378 | 4.9123 | 14.7601 | 1.1127 |
| REQUEST | 1000 | 72393.6258 | 72.3936 | 8.6726 | 48.1320 | 0.2763 |
| INTERVAL | 1 | 82046.5276 | 82046.5276 | 0.0015 | 0.0052 | 0.2438 |
| INTERVAL | 100 | 95594.6026 | 955.9460 | 0.0382 | 1.0873 | 0.2092 |
| INTERVAL | 1000 | 95431.9320 | 95.4319 | 0.3431 | 87.8052 | 0.2096 |

## Notes

- Each run writes all records to a new DurableCollection, then closes it. Flushes and compactions that the writes start are included.
- records/s = records / time from open to the end of close; close drains the last INTERVAL writes, so every record is durable at the end of the time.
- batch p50/p99 = time of one upsert call. REQUEST: append, force, records table, memtable. INTERVAL: append only, except when a flush is due.
- One writer thread. On macOS, FileChannel.force and the SQLite commit points use F_FULLFSYNC (JDK-8080589; PRAGMA fullfsync=ON), which flushes the drive cache. One force cost 3.8 ms on this machine.

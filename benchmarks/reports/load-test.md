# HTTP load test: search throughput and latency

Generated: 2026-12-08T05:39:35.691368Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 4096
- jvm_args: [-Xmx4g]

## Parameters

- dataset: BEIR fiqa (57638 documents, BAAI/bge-base-en-v1.5)
- dim: 768
- k: 10
- queries (cycled): 648
- warmup s: 5
- measure s: 20
- server heap: -Xmx4g

## Results

| operation | clients | records/s | seconds | threads |
|---|---|---|---|---|
| upsert (batches of 500) | 1 | 3207.5919 | 17.9692 | platform |
| search vector | 1 | null | null | platform |
| search vector | 4 | null | null | platform |
| search vector | 16 | null | null | platform |
| search vector | 64 | null | null | platform |
| search keyword | 1 | null | null | platform |
| search keyword | 4 | null | null | platform |
| search keyword | 16 | null | null | platform |
| search keyword | 64 | null | null | platform |
| search hybrid | 1 | null | null | platform |
| search hybrid | 4 | null | null | platform |
| search hybrid | 16 | null | null | platform |
| search hybrid | 64 | null | null | platform |
| search vector | 1 | null | null | virtual |
| search vector | 4 | null | null | virtual |
| search vector | 16 | null | null | virtual |
| search vector | 64 | null | null | virtual |
| search keyword | 1 | null | null | virtual |
| search keyword | 4 | null | null | virtual |
| search keyword | 16 | null | null | virtual |
| search keyword | 64 | null | null | virtual |
| search hybrid | 1 | null | null | virtual |
| search hybrid | 4 | null | null | virtual |
| search hybrid | 16 | null | null | virtual |
| search hybrid | 64 | null | null | virtual |

## Notes

- Closed loop: each client sends its next request when the previous response arrives. Client and server run on the same machine and share its CPUs.
- The server runs twice on the same data directory: Tomcat platform threads, then virtual threads (spring.threads.virtual.enabled), in the same run.
- Search is exact (collections of this size have no graphs, ADR-0004).

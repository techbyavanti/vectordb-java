# ADR-0009: HTTP API of the service

Status: Accepted
Date: 2026-12-07

## Context

Phase 3 makes the library a network service (gap G6): one process serves many collections over HTTP, with authentication, validation, limits, and OpenAPI documentation. The Spring Boot rules are in `docs/engineering-standards.md` section 4.

## Open-source designs compared

Sources read on 2026-12-07: the Qdrant OpenAPI file (`docs/redoc/master/openapi.json` in `qdrant/qdrant`), the Chroma server routes (`rust/frontend/src/server.rs` in `chroma-core/chroma`), and the Weaviate OpenAPI file (`openapi-specs/schema.json` in `weaviate/weaviate`). For paging, read on 2026-12-14: Qdrant `lib/collection/src/collection/point_ops.rs` (`scroll_by`) and `lib/shard/src/scroll.rs`, the Chroma `Collection.get` (`chromadb/api/models/Collection.py`), and the Weaviate cursor (`entities/filters/cursor.go`, `usecases/objects/query.go`). Versions: Maven Central metadata for Spring Boot and springdoc-openapi.

| Topic | Qdrant | Chroma | Weaviate | This project |
|---|---|---|---|---|
| Prefix and version | none | `/api/v2` | `/v1` | `/v1` |
| Create a collection | `PUT /collections/{name}` | `POST .../collections` (name in body) | `POST /schema` | `PUT /v1/collections/{name}` |
| Upsert | `PUT /collections/{name}/points` | `POST .../collections/{id}/upsert` | `POST /batch/objects` | `PUT /v1/collections/{name}/records` |
| Get one record | `GET /collections/{name}/points/{id}` | `POST .../get` (IDs in body) | `GET /objects/{class}/{id}` | `GET /v1/collections/{name}/records/{id}` |
| Delete records | `POST /collections/{name}/points/delete` | `POST .../delete` | `DELETE /batch/objects` (body) | `POST /v1/collections/{name}/records/delete` |
| Page through records | `POST /collections/{name}/points/scroll`: `offset` (an ID, inclusive), `limit` (default 10), `filter`, `with_vector` (default false); ordered by ID; reads `limit + 1` points and returns the last one as `next_page_offset` | `POST .../get` with `limit` and `offset` (a count to skip) | `GET /objects?after={id}&limit=n`: a cursor in ID order, exclusive | `POST /v1/collections/{name}/records/scroll`: `after` (an ID, exclusive), `limit`, `filter`, `withVectors`; ordered by ID; returns `next` |
| Search | `POST /collections/{name}/points/query` (one query API, with fusion) | `POST .../query` and `.../search` | `POST /graphql` | `POST /v1/collections/{name}/search` with a `mode` |
| Filter syntax | `must`, `should`, `must_not` with `match` and `range` | `where` with `$eq`, `$in`, `$gt`, `$and`, `$or` | GraphQL `where` | Chroma-style operators |
| Authentication | header `api-key`, or bearer token | header `x-chroma-token` | OIDC | header `X-API-Key` |
| Health | `/healthz`, `/livez`, `/readyz` | `/api/v2/heartbeat` | `/.well-known/live`, `/ready` | Actuator `/actuator/health/liveness`, `/readiness` |
| Errors | `{"status": {"error": "..."}}` | JSON error | JSON error list | RFC 9457 Problem Details |

## Decision

### Resources

| Method and path | Result |
|---|---|
| `GET /v1/collections` | 200, all collections with their settings |
| `PUT /v1/collections/{name}` | 201 with the collection; 409 when it exists |
| `GET /v1/collections/{name}` | 200, settings and record count |
| `DELETE /v1/collections/{name}` | 204; the directory is deleted |
| `PUT /v1/collections/{name}/records` | 200, `{"upserted": n}` |
| `GET /v1/collections/{name}/records/{id}` | 200 with the record, 404 when it does not exist |
| `POST /v1/collections/{name}/records/delete` | 200, `{"deleted": n}` |
| `POST /v1/collections/{name}/records/scroll` | 200, `{"records": [...], "next": id or null}` |
| `POST /v1/collections/{name}/search` | 200, `{"hits": [...]}` |
| `POST /v1/collections/{name}/flush` | 204 |
| `POST /v1/collections/{name}/compact` | 200, `{"compactions": n}` |

- Collection names match `[a-z0-9][a-z0-9_-]{0,63}`. A name is also a directory name under the data directory, so the pattern also prevents path traversal.
- Create with `PUT` as Qdrant does: the client names the resource. The body has `dim`, `metric`, optional `storage`, and optional `indexedFields` (metadata fields with an index for filters, at most 32; ADR-0004 decision 7). A second `PUT` with the same name is a conflict, not an update, because dimension, metric, storage, and indexed fields cannot change. A collection response lists its `indexedFields`.
- Delete records with `POST .../delete`, as Qdrant and Chroma do: a `DELETE` with a body is not portable.
- Scroll pages through the live records in ID order (keyset paging), as the Qdrant scroll and the Weaviate cursor do:
  - The body has `after` (the `next` value of the previous page; absent for the first page), `limit`, an optional `filter`, and `withVectors` (default false, as in Qdrant, because vectors make a page large).
  - The service reads `limit + 1` matching records, as Qdrant does. When there is one more, `next` is the ID of the last record of the page; else `next` is null.
  - `after` is exclusive, as in Weaviate, so `next` is the last ID that the client has. IDs compare as UTF-8 bytes.
  - A page is read from the records table through the unique index on `id`, after the undrained writes are applied, under the writer lock. Each page shows the newest committed state; there is no snapshot across pages. A record that no write touches is in exactly one page.
  - A count offset (Chroma) is not used: its cost grows with the offset, and a write before the offset moves records between pages.
  - A filter is checked on the metadata in the records table. A filter that matches few records reads many rows for one page.
- Search has one endpoint with `mode` = `vector`, `keyword`, or `hybrid` (ADR-0006), as Qdrant has one query API. `vector` needs `vector`; `keyword` needs `text`; `hybrid` needs both and takes optional `fusion` settings (`rrfK`, `candidateK`, `vectorWeight`, `keywordWeight`).

### Filters

- JSON in the Chroma (MongoDB-like) style, mapped to `dev.vectordb.Filters`: `{"field": {"$eq": v}}`, `$in` (list), `$gt`, `$gte`, `$lt`, `$lte` (numbers), `{"$and": [...]}`, `{"$or": [...]}`. A map with several fields is an `and`. It is shorter than the Qdrant syntax, and the core filters already have these operators.
- An unknown operator, a wrong value type, or nesting deeper than 8 levels is a 400 error.

### Errors

- RFC 9457 Problem Details (`application/problem+json`) from one `@RestControllerAdvice`, with the extension fields `code` (a stable, machine-readable string such as `collection_not_found`) and, for validation errors, `errors` (a list of `field` and `message`).

### Authentication

- When `vectordb.security.api-key` is set (from an environment variable), every `/v1/**` request needs the header `X-API-Key` with that value; else 401 as Problem Details. The key is compared with `MessageDigest.isEqual`, in constant time. Health, `/actuator/info`, the OpenAPI pages, and the web UI files at `/ui/` (ADR-0011) need no key.
- When no key is set, the service accepts requests without a key and logs a warning at start. This is for local use only.

### Limits

- Request body: at most `vectordb.limits.max-request-bytes` (default 32 MiB); larger is 413.
- Records per upsert, IDs per delete, and records per scroll page: at most `vectordb.limits.max-batch` (default 1,000). A scroll without `limit` returns 10 records, or `max-batch` when it is smaller.
- `k`: at most `vectordb.limits.max-k` (default 1,000).
- Collections: the data directory holds one directory per collection. All collections found at start are opened.
- `/actuator/info` shows the version, the durability mode, whether a key is required, whether the web UI is served, and the three limits (ADR-0011), so that clients can size their batches. It never shows the key.

### Stack

- Spring Boot 4.2.0 (Spring Framework 7; the latest release, from 2026-11-19), Spring Web MVC on Tomcat, Spring Security, Actuator, Bean Validation.
- springdoc-openapi 3.2.1 (built on Spring Boot 4.2.0): `/v3/api-docs` and `/swagger-ui`.
- Module `vectordb-server`. Layers: controller (HTTP and DTOs) → service (`CollectionService`) → `vectordb-core`. Controllers do not use core types; ArchUnit checks this.

## Load test

Report: `benchmarks/reports/load-test.md` (`LoadTestReport`). BEIR FiQA: 57,638 documents with text and BAAI/bge-base-en-v1.5 embeddings (768 dimensions, cosine), loaded over HTTP; `k = 10`; closed-loop clients, 5 s warm-up and 20 s measured per point. Client and server run on the same machine (10 CPUs) and share them. The load generator uses the JDK `HttpClient` in `vectordb-bench`, so it needs no other tool (k6, Gatling, and wrk each need a separate install and their own scripts).

| Operation | 1 client | 4 clients | 16 clients | 64 clients |
|---|---|---|---|---|
| Search, vector (QPS) | 24.6 (p50 39 ms) | 105.4 | 221.5 | 220.7 (p50 282 ms) |
| Search, keyword (QPS) | 9.2 (p50 107 ms) | 32.3 | 51.2 | 48.5 |
| Search, hybrid (QPS) | 6.7 (p50 143 ms) | 25.7 | 44.5 | 42.5 |

- Upsert: 3,208 records per second (batches of 500, with text), one client.
- Vector search scales with the clients up to the CPU limit (about 220 QPS from 16 clients). Search is exact at this size (ADR-0004).
- Keyword and hybrid search scale to about 50 and 45 QPS. Before keyword search moved to read-only connections (ADR-0006), 8 clients reached only 7.0 QPS, because every keyword search took the writer lock (lesson L25).
- Virtual threads (`spring.threads.virtual.enabled`): the same throughput as Tomcat platform threads, within 3%, at every point, and a lower p99 at 64 clients in this one run (hybrid 1,580 against 2,655 ms). The work is limited by CPU and by the reader pool, not by threads. Virtual threads stay off.
- No request failed.

## Consequences

- One process owns each data directory, because each collection has one writer (ADR-0001). Two service instances must not share a data directory.
- The service must run with `--enable-native-access=ALL-UNNAMED` for the SQLite driver (ADR-0007). The executable JAR sets `Enable-Native-Access: ALL-UNNAMED` in its manifest.
- A deleted collection is closed first; requests that were in progress on it fail with 404.
- Tests: MockMvc tests for every endpoint, every error code, and authentication failure.

## Alternatives considered

- **gRPC.** Faster for large vectors, but it needs a second interface definition and client generation. Rejected for this version; HTTP with JSON is enough for the measured loads.
- **GraphQL search (Weaviate).** A second query language. Rejected.
- **Qdrant filter syntax.** More expressive (`must_not`, nested objects), but longer and not needed by the core filters. Rejected.
- **API key as a bearer token.** Equivalent in security. One header is simpler to document. Rejected for now.
- **Spring WebFlux.** The core API blocks (file and SQLite I/O), so a reactive stack would only move the blocking to other threads. Rejected; virtual threads are measured in the load test instead.

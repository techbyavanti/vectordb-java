# ADR-0011: Web UI: a React app served by the service at `/ui/`

Status: Accepted
Date: 2026-12-08

## Context

Plan Phase 5: the owner asked for a simple React UI to try search. With it, a user can load collections, search them, and do all operations, as the Elasticsearch tools allow. The HTTP API is in ADR-0009.

The plan left two questions open:
- Where does the UI run: in the service (same origin) or in its own container (CORS)?
- How does a user search by text without an embedding model?

## Open-source designs compared

Sources read on 2026-12-08:
- Qdrant web UI: `qdrant/qdrant-web-ui` (README, `package.json`, `src/`).
- Qdrant server: `qdrant/qdrant` (`tools/sync-web-ui.sh`, `src/actix/mod.rs`).
- elasticvue: `cars10/elasticvue` (README, `package.json`).
- The Kibana Console guide.

| Topic | Qdrant web UI | elasticvue | Kibana Console | This project |
|---|---|---|---|---|
| Stack | React 19, Vite 6, MUI 7, axios, Monaco editor | Vue 3, Quasar, Pinia, Vite, CodeMirror | Part of Kibana | React 19, Vite 8, TypeScript; no component library, no HTTP client library, no editor library |
| Delivery | Served by the Qdrant server: `sync-web-ui.sh` unzips the release build into a static folder; the server adds the UI path to the API-key whitelist; also runs as a standalone app | Desktop app, browser extension, hosted web app, self-hosted, Docker | Inside Kibana | Served by `vectordb-server` from a folder (`vectordb.ui-dir`) at `/ui/`; the UI path is open, the API stays behind the key |
| Cross-origin | Same origin when the server serves it | The web and Docker versions need `http.cors.allow-origin` on Elasticsearch | Same origin | Same origin, so no CORS settings |
| Request console | Monaco editor (dependency) | REST queries with a saved query library | `GET /_search` and a JSON body on the next lines; history of the last 500 requests; Ctrl/Cmd+Enter runs | The Kibana syntax: `METHOD /path`, then a JSON body; Ctrl/Cmd+Enter; history of the last 50 requests in the browser |
| Data | Uploads (Uppy) | Document search and edit | Any request | JSON Lines upload in batches, with progress |

## Decision

1. **Module.** `vectordb-ui/` is an npm project. It uses React 19, Vite 8, and TypeScript in strict mode. It has only two runtime dependencies, `react` and `react-dom`:
   - Navigation uses the URL hash.
   - Styles are plain CSS with color tokens for light and dark themes.
   - The console uses a `textarea`.
   - Requests use `fetch`.

   Versions are exact and at least two weeks old, and `package-lock.json` is committed. The Maven build stays JDK-only. A separate CI job runs `npm ci`, the type check, the tests (Vitest), and the build.
2. **Delivery.** `vectordb-server` serves the built files from the folder `vectordb.ui-dir` at `/ui/`, as Qdrant serves its static folder:
   - With an empty setting (the default), the server serves no UI.
   - `/ui/**` is open, because the files hold no data. The UI sends the API key with each `/v1` request, so the data stays behind the key.
   - Same origin means no CORS settings.
   - `scripts/run.sh start` builds the UI when npm is present and passes the folder. The Docker image builds the UI in a Node stage and sets `VECTORDB_UI_DIR`.
3. **API key.** The user types the key once. The UI keeps it in `sessionStorage`, so it is removed when the tab closes, and sends it in `X-API-Key`. The key is never written to the console history.
4. **Service settings.** `/actuator/info` shows the service version and the limits: largest batch, largest `k`, largest request body. These values are not secret. The UI reads them to size its upload batches and to show the settings. The `/v1` API does not change.
5. **Pages.**
   - **Collections:** list, create (with optional indexed fields for filters, ADR-0004 decision 7), describe, delete (the user types the name to confirm), flush, and compact.
   - **Load:** a JSON Lines file with one record per line (`id`, `vector`, `metadata`, `text`), sent in batches of up to the service limit, with progress and a stop button.
   - **Search:** vector, keyword, and hybrid modes; `k`; a JSON filter in the ADR-0009 syntax; fusion settings; results with scores and metadata; "more like this" (vector search with a result's stored vector).
   - **Records:** a list of records in ID order, page by page, with a filter (the scroll endpoint of ADR-0009); get by ID (vector, metadata, text); delete.
   - **Console:** any request, with the JSON response and its status.
   - **Service:** health and the settings of decision 4.
6. **Text without an embedding model.** The UI does not embed text. A user can:
   - search text in keyword mode;
   - use "more like this" with a stored vector;
   - paste a vector.

   `scripts/datasets/beir_to_jsonl.py` writes a BEIR set with its precomputed BGE embeddings as a JSON Lines file, so a user can load, for example, SciFact through the UI.

## Measured result

Checked on 2026-12-08 with the service started by `scripts/run.sh start`. The pages were driven in headless Chrome with `puppeteer-core`, installed outside the project.

- **Full flow with an API key:**
  - The steps: create a collection, upload BEIR SciFact through the Load page, keyword search, "more like this", hybrid search, a bad filter, a record with its vector, a console request, and the Service page.
  - Results: the upload sent 5,183 of 5,183 records. "More like this" returned the clicked record first, with score 1.0000. The bad filter showed `the filter is not valid JSON`. At 390 px width the page has no horizontal scroll.
  - The run found one defect: the browser asked for `/favicon.ico`, which is behind the API key and got 401. The page now declares an empty icon.
- **Two sets loaded through the Create and Load pages:** SciFact (5,183 records) and NFCorpus (3,633 records), 768-d BGE vectors, cosine.
- **Search quality through the HTTP API** on those collections (`scripts/eval/http_search_check.py`): each test query that has relevance judgments is searched with its precomputed vector and its text.

| Set | Queries | Mode | P@1 | recall@10 |
|---|---|---|---|---|
| SciFact | 300 | vector | 0.623 | 0.874 |
| SciFact | 300 | keyword | 0.543 | 0.796 |
| SciFact | 300 | hybrid | 0.633 | 0.893 |
| NFCorpus | 323 | vector | 0.477 | 0.178 |
| NFCorpus | 323 | keyword | 0.433 | 0.149 |
| NFCorpus | 323 | hybrid | 0.514 | 0.184 |

- Hybrid search with the default fusion has the best P@1 and recall@10 on both sets, as in the library measurement (ADR-0006, `benchmarks/reports/hybrid-beir.md`).
- NFCorpus has low recall@10 because its queries have many relevant documents each.

## Consequences

- One process serves the API and the UI. There is no CORS configuration, and the API key protects the data as before.
- The UI needs Node only to build. The service JAR and the Maven build do not need it. A service started without `vectordb.ui-dir` has no UI.
- A text query in vector mode needs a vector from the user or from a stored record. Text search without a vector uses keyword mode.
- Without an editor library, the console has no syntax highlighting or autocomplete.
- The UI shows only what the API returns. It goes back to an earlier page of records with the `after` values that it keeps; it cannot go to a page by number.
- The browser test is a manual check: CI runs the unit tests and the build of the UI, but no browser. A browser test in CI needs a test tool (for example Playwright) as a new dependency, compared in an ADR first. It is in the backlog.

## Alternatives considered

- **Its own container with CORS (elasticvue).** Two origins and CORS settings on the service. Rejected: same origin is simpler and safer.
- **UI files inside the server JAR.** The Maven build would need Node (for example through `frontend-maven-plugin`, which downloads Node and npm). Rejected: a folder keeps the Maven build JDK-only, as Qdrant keeps the UI out of its server build.
- **Component library (MUI) and Monaco editor (Qdrant).** Faster to build large pages, but many dependencies and a larger bundle. Rejected for six simple pages.
- **Embedding model in the service or the browser.** A model of about 400 MB, or a network service. Rejected for this phase.
- **API key in `localStorage`.** It would stay after the browser closes. Rejected.

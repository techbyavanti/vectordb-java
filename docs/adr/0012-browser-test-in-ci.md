# ADR-0012: Browser test of the web UI in CI with Playwright

Status: Accepted
Date: 2026-12-16

## Context

Plan Phase 6 item 3. The web UI (ADR-0011) has Vitest tests for its logic, and CI builds it. A manual run in headless Chrome found a defect that no test covered: the browser asked for `/favicon.ico`, which is behind the API key, and got 401 (lesson L31). The acceptance: CI runs the UI flow (create, load, search, records, delete) in a browser on each push, and fails on a defect such as that 401.

The test needs a new dependency. The plan requires a comparison first.

## Open-source designs compared

Sources read on GitHub and npm on 2026-12-16:
- elasticvue: `cars10/elasticvue` (`playwright.config.ts`, `Makefile`, `.github/workflows/test.yml`, `tests/e2e/`).
- Qdrant web UI: `qdrant/qdrant-web-ui` (`package.json`, `.github/workflows/test.yml`).
- Grafana: `grafana/grafana` (`package.json`).
- Kibana: `elastic/kibana` (`package.json`).
- The npm registry: versions, release dates, and dependencies of `@playwright/test`, `puppeteer`, and `cypress`.

| Topic | elasticvue | Qdrant web UI | Grafana | Kibana | This project |
|---|---|---|---|---|---|
| Browser test tool | Playwright (`@playwright/test` 1.64) | None in CI; Vitest unit tests only | Playwright 1.65.2 | Playwright 1.65.2; also Cypress, Puppeteer, and Selenium in `package.json` | Playwright 1.65.2 |
| Backend under test | Mocked responses (`tests/e2e/mocks`), and a Docker build for one test file | None | Not read | Not read | The Docker image of the service, with an API key and an empty data folder |
| Browsers | Chromium on each run; Firefox and WebKit for tagged tests | None | Not read | Not read | Chromium |
| Retries in CI | 2 | None | Not read | Not read | 0 |
| Report on failure | HTML report; trace on the first retry; screenshot on failure | None | Not read | Not read | HTML report, trace, and screenshot as a CI artifact |

| Tool | Packages that npm installs | Test runner | Notes |
|---|---|---|---|
| Playwright (`@playwright/test` 1.65.2) | 3 (`@playwright/test`, `playwright`, `playwright-core`) | Included, with steps, traces, and projects | Downloads its own Chromium build; `install --with-deps` adds the Linux libraries in CI |
| Puppeteer 26.2.0 | 6 direct dependencies, among them `chromium-bidi` and `@puppeteer/browsers` | None: needs Vitest or Jest around it | Used for the manual run of lesson L31 |
| Cypress 16.6.0 | 38 direct dependencies | Included | Runs the test inside the browser, so a test cannot easily watch requests that the browser makes outside the page |

## Decision

1. **Tool.** `@playwright/test` 1.65.2 as an exact development dependency of `vectordb-ui`. It is the version that Grafana and Kibana use, and it was released on 2026-12-01. `@types/node` 24.19.4 (released on 2026-11-25) gives the Node.js types for the test files. Vite and Vitest name it as an optional peer dependency in this range. It adds one package, `undici-types`.
2. **Browser.** The full Chromium build in new headless mode (`channel: "chromium"`). A check on 2026-12-16, against the UI without its empty icon, showed:
   - The default headless shell did not request `/favicon.ico`.
   - Full Chromium and the installed Chrome requested it, and got 401.
   - Playwright's own request events did not show the request in any of these modes. Only the Chrome DevTools Protocol (CDP) network events showed it.
3. **Problem watch.** Each test opens a CDP session and records every response with status 400 or more, every failed request, every uncaught page error, and every console error. The test fails when the list is not empty at the end. The only expected failure is a 401 from `/v1/` before the test enters the API key.
4. **Tests.** Two tests in `vectordb-ui/e2e/`:
   - `ui-flow.spec.ts` follows the flow of lesson L31 in steps: the key prompt, create a collection with an indexed field, load 25 records from a JSON Lines file, keyword search, "more like this" (the same record first, score 1.0000), a filter on the indexed field, a filter that is not JSON, browse pages of 10 records forward and back, open and delete a record, and delete the collection.
   - `phone.spec.ts` opens each page at 390 px width and checks that no page scrolls sideways.
   The test data is generated in the test, so the test needs no data download.
5. **Service under test.** `scripts/run.sh e2e` starts a new service with a random API key and an empty data folder on port 18080, runs the tests, and stops the service. Without `--docker` it uses the JAR and the built UI. With `--docker` it uses the Docker image through Docker Compose (project `vectordb-e2e`) and removes the volume at the end.
6. **CI.** The `docker` job installs Chromium with its system libraries, runs `scripts/run.sh e2e --docker`, and uploads the HTML report, the trace, and the screenshot when a test fails. The job tests the image that users run.
7. **No retries.** A test that fails once shows a defect or a timing problem to fix. Retries would hide it.
8. **Type checks.** `npm run build` and `npm run typecheck` also check the test files (`e2e/tsconfig.json`).

## Measured result

Checked on 2026-12-16 on the development machine:

- With the JAR, both tests pass in 4.2 to 7.5 s; `scripts/run.sh e2e` with the build of the JAR and the UI takes about 47 s.
- With `--docker`, both tests pass against the image in 5.4 to 8.6 s; the run with the image build takes about 77 s. The script removes the container, the network, and the volume at the end.
- Mutation check: without the empty icon in `index.html`, both tests fail with `401 /favicon.ico`. With the icon, both pass.

## Consequences

- CI downloads Chromium and its system libraries in the `docker` job.
- The tests run only in Chromium, because the problem watch uses CDP. Firefox and WebKit are not tested.
- The flow uses 25 records with 4 dimensions. It checks that the pages work, not search quality or speed; `scripts/eval/http_search_check.py` and the reports measure those.
- A UI change that renames a label or a button must also change the test.

## Alternatives considered

- **Puppeteer with Vitest.** The manual run of lesson L31 used it. It needs a separate runner, and it has no built-in traces or HTML report. Rejected.
- **Cypress.** More dependencies, and the test runs in the browser, so requests outside the page are hard to watch. Rejected.
- **Playwright's request events only.** They did not show the icon request, so the test passed with the defect. Rejected.
- **Test against the Vite development server with mocked responses (elasticvue).** Faster, but it does not test the served build, the API key, or the Docker image. Rejected.
- **Retries in CI (elasticvue).** Rejected, see decision 7.

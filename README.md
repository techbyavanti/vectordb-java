# vectordb (Java)

A vector database in Java 25: durable collections, HNSW search, metadata filters, BM25 keyword search, and hybrid search, served over HTTP. The core library uses only JDK packages and the SQLite JDBC driver.

Latest release: [v0.5.0](https://github.com/techbyavanti/vectordb-java/releases/tag/v0.5.0) ([changes](CHANGELOG.md)).

## Quick start

With Docker:

```bash
scripts/run.sh start --docker     # service at http://localhost:8080, web UI at /ui/
scripts/run.sh smoke              # create a collection, write, search
scripts/run.sh stop --docker
```

Without Docker (JDK 25 and Maven 3.9; Node.js 24 for the web UI):

```bash
scripts/run.sh start
scripts/run.sh smoke
scripts/run.sh stop
```

A search over HTTP:

```bash
curl -X PUT localhost:8080/v1/collections/docs -H 'Content-Type: application/json' \
     -d '{"dim": 3, "metric": "cosine"}'
curl -X PUT localhost:8080/v1/collections/docs/records -H 'Content-Type: application/json' \
     -d '{"records": [{"id": "a", "vector": [1, 0, 0], "metadata": {"year": 2024}, "text": "red apple"}]}'
curl localhost:8080/v1/collections/docs/search -H 'Content-Type: application/json' \
     -d '{"mode": "hybrid", "vector": [1, 0, 0], "text": "apple", "k": 5, "filter": {"year": {"$gte": 2020}}}'
```

Web UI: `http://localhost:8080/ui/`. API documentation: `http://localhost:8080/swagger-ui.html`.

## Modules

| Module | Contents |
|---|---|
| `vectordb-core` | The database library |
| `vectordb-server` | The HTTP service (Spring Boot) |
| `vectordb-ui` | The web UI (React, TypeScript) |
| `vectordb-eval` | Dataset loaders and ranking metrics |
| `vectordb-bench` | Benchmarks and reports |

## Documents

- [Runbook](docs/runbook.md): build, test, run, back up, solve problems, run benchmarks.
- [Plan](docs/plan.md): phases, status, and backlog.
- [Architecture decisions](docs/adr/): one file for each decision, with the measurements.
- [Engineering standards](docs/engineering-standards.md) and [lessons learned](docs/lessons-learned.md).
- [Benchmark reports](benchmarks/reports/).

## License

MIT. See [LICENSE](LICENSE).

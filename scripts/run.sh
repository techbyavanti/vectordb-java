#!/usr/bin/env bash
# One entry point for the common tasks, with Docker or without it. See docs/runbook.md.
#
#   scripts/run.sh <command> [--docker] [arguments]
#
# Commands:
#   build                 Compile, test, and check everything (mvn -B verify).
#   package               Build the JARs without tests.
#   test                  Full build plus the JDK-only checks (scripts/test.sh).
#   start                 Start the service in the background (http://localhost:$PORT, web UI at /ui/).
#   ui                    Build the web UI (vectordb-ui, needs npm); start serves it.
#   ui-dev                Run the web UI with live reload on port 5173 against a running service.
#   stop                  Stop the service (graceful: every collection is flushed).
#   status                Show whether the service is ready.
#   logs                  Follow the service log.
#   smoke                 Create a collection, write, search, and delete it (needs a running service).
#   e2e                   Browser test of the web UI (Playwright): starts its own service with an API key
#                         and an empty data folder on port $E2E_PORT, runs the test, and stops the service.
#   bench <Report> [args] Run a report of vectordb-bench, for example: bench AnnReport --datasets sift-128-euclidean
#   data [sets...]        Download datasets into data/ (default: sift-128-euclidean glove-100-angular scifact).
#   embed [sets...]       Embed BEIR sets with BGE-base (default: scifact nfcorpus fiqa hybrid-smoke).
#
# --docker runs the command in Docker: build, package, and test in a Maven container; start, stop,
# status, and logs with docker compose (the image contains the web UI); bench in a JDK container.
# e2e with --docker tests the Docker image. data, embed, ui, and ui-dev run locally only.
#
# Environment: PORT (8080), VECTORDB_DATA_DIR (./data/collections, without Docker),
# VECTORDB_API_KEY (empty: no authentication), HEAP (heap of bench reports, 10g), E2E_PORT (18080).
set -euo pipefail
cd "$(dirname "$0")/.."

PORT="${PORT:-8080}"
HEAP="${HEAP:-10g}"
VERSION="$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' pom.xml | head -1)"
SERVER_JAR="vectordb-server/target/vectordb-server-${VERSION}.jar"
BENCH_JAR="vectordb-bench/target/benchmarks.jar"
PID_FILE="target/server.pid"
LOG_FILE="target/server.log"
MAVEN_IMAGE="maven:3.9-eclipse-temurin-25"
JDK_IMAGE="eclipse-temurin:25-jdk-noble"
# Native access for the SQLite driver; the Vector API for the fast scoring loops (ADR-0010).
JVM_FLAGS=(--enable-native-access=ALL-UNNAMED --add-modules jdk.incubator.vector)

die() { echo "error: $*" >&2; exit 1; }

# Runs Maven, locally or in a container that keeps its repository in the volume vectordb-m2.
maven() {
  if [ "$DOCKER" = 1 ]; then
    docker run --rm -v "$PWD":/src -w /src -v vectordb-m2:/root/.m2 "$MAVEN_IMAGE" mvn -B "$@"
  else
    mvn -B "$@"
  fi
}

need_jar() { [ -f "$1" ] || maven -q package -DskipTests; }

UI_DIR="vectordb-ui/dist"

cmd_ui() {
  [ "$DOCKER" = 0 ] || die "ui runs locally only; the Docker image builds the UI itself"
  command -v npm >/dev/null || die "npm not found: install Node.js 24 or later to build the web UI"
  (cd vectordb-ui && npm ci --no-audit --no-fund && npm run build)
  echo "ok: web UI built in ${UI_DIR}"
}

cmd_ui_dev() {
  [ "$DOCKER" = 0 ] || die "ui-dev runs locally only"
  command -v npm >/dev/null || die "npm not found: install Node.js 24 or later"
  ready || die "no service at $(url); run: scripts/run.sh start"
  (cd vectordb-ui && npm ci --no-audit --no-fund && VECTORDB_URL="$(url)" npm run dev)
}

# Arguments that make the service serve the web UI, when it is built (or can be built).
ui_args() {
  if [ ! -f "${UI_DIR}/index.html" ] && command -v npm >/dev/null; then cmd_ui >&2; fi
  if [ -f "${UI_DIR}/index.html" ]; then echo "--vectordb.ui-dir=${UI_DIR}"; fi
}

url() { echo "http://localhost:${PORT}"; }

ready() { curl -fsS "$(url)/actuator/health/readiness" >/dev/null 2>&1; }

cmd_start() {
  if [ "$DOCKER" = 1 ]; then
    docker compose up -d --build --wait
  else
    if ready; then die "a service already answers on port ${PORT}"; fi
    need_jar "$SERVER_JAR"
    mkdir -p target
    local ui
    ui="$(ui_args)"
    nohup java "${JVM_FLAGS[@]}" -jar "$SERVER_JAR" --server.port="$PORT" ${ui} \
      >"$LOG_FILE" 2>&1 &
    echo $! >"$PID_FILE"
    for _ in $(seq 1 60); do ready && break; sleep 1; done
    ready || die "the service did not become ready; see ${LOG_FILE}"
  fi
  echo "ok: service ready at $(url) (web UI: $(url)/ui/)"
}

cmd_stop() {
  if [ "$DOCKER" = 1 ]; then
    docker compose down # keeps the data volume; add -v to delete it
  else
    [ -f "$PID_FILE" ] || die "no ${PID_FILE}: the service was not started with this script"
    pid="$(cat "$PID_FILE")"
    kill -TERM "$pid" 2>/dev/null || true # graceful shutdown flushes every collection
    for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    rm -f "$PID_FILE"
  fi
  echo "ok: service stopped"
}

cmd_status() {
  if [ "$DOCKER" = 1 ]; then docker compose ps; fi
  if ready; then echo "ready: $(url)"; else echo "not ready: $(url)"; exit 1; fi
}

cmd_logs() {
  if [ "$DOCKER" = 1 ]; then docker compose logs -f; else tail -f "$LOG_FILE"; fi
}

cmd_smoke() {
  ready || die "no service at $(url); run: scripts/run.sh start"
  local h=(-fsS -H 'Content-Type: application/json')
  if [ -n "${VECTORDB_API_KEY:-}" ]; then h+=(-H "X-API-Key: ${VECTORDB_API_KEY}"); fi
  local c="$(url)/v1/collections/smoke-test"
  curl "${h[@]}" -X PUT "$c" -d '{"dim": 3, "metric": "cosine"}' >/dev/null
  curl "${h[@]}" -X PUT "$c/records" \
    -d '{"records": [{"id": "a", "vector": [1, 0, 0], "text": "red apple"},
                     {"id": "b", "vector": [0, 1, 0], "text": "green pear"}]}' >/dev/null
  local hits
  hits="$(curl "${h[@]}" "$c/search" -d '{"mode": "hybrid", "vector": [1, 0, 0], "text": "apple", "k": 1}')"
  curl "${h[@]}" -X DELETE "$c" >/dev/null
  case "$hits" in
    *'"id":"a"'*) echo "ok: smoke test passed ($hits)" ;;
    *) die "unexpected search result: $hits" ;;
  esac
}

# Runs the browser test (ADR-0012) against a new service: the JAR with the built UI, or the Docker
# image with --docker. The service gets a new API key and an empty data folder, and stops at the end.
cmd_e2e() {
  command -v npm >/dev/null || die "npm not found: install Node.js 24 or later"
  PORT="${E2E_PORT:-18080}"
  ready && die "a service already answers on port ${PORT}; set E2E_PORT to a free port"
  local key="e2e-$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
  (cd vectordb-ui && npm ci --no-audit --no-fund && npx playwright install chromium)
  if [ "$DOCKER" = 1 ]; then
    # The trap runs after this function returns, so it names the project directly.
    trap '[ $? = 0 ] || docker compose -p vectordb-e2e logs --tail 100; docker compose -p vectordb-e2e down -v' EXIT
    PORT="$PORT" VECTORDB_API_KEY="$key" docker compose -p vectordb-e2e up -d --build --wait --wait-timeout 180
  else
    maven -q package -DskipTests
    (cd vectordb-ui && npm run build)
    local data
    data="$(mktemp -d target/e2e-data.XXXXXX)"
    VECTORDB_API_KEY="$key" VECTORDB_DATA_DIR="$data" nohup java "${JVM_FLAGS[@]}" -jar "$SERVER_JAR" \
      --server.port="$PORT" --vectordb.ui-dir="$UI_DIR" >target/e2e-server.log 2>&1 &
    local pid=$!
    # wait returns the signal status of the stopped service; '|| true' keeps set -e from ending the trap.
    trap "kill -TERM $pid 2>/dev/null || true; wait $pid 2>/dev/null || true; rm -rf '$data'" EXIT
    for _ in $(seq 1 60); do ready && break; sleep 1; done
    ready || die "the service did not become ready; see target/e2e-server.log"
  fi
  (cd vectordb-ui && VECTORDB_URL="$(url)" VECTORDB_API_KEY="$key" npx playwright test)
  echo "ok: browser test passed"
}

cmd_bench() {
  [ $# -ge 1 ] || die "usage: scripts/run.sh bench <Report> [args]"
  local report="$1"; shift
  need_jar "$BENCH_JAR"
  if [ "$DOCKER" = 1 ]; then
    docker run --rm -v "$PWD":/src -w /src "$JDK_IMAGE" java -Xmx"$HEAP" \
      "${JVM_FLAGS[@]}" -cp "$BENCH_JAR" "dev.vectordb.bench.${report}" "$@"
  else
    java -Xmx"$HEAP" "${JVM_FLAGS[@]}" -cp "$BENCH_JAR" \
      "dev.vectordb.bench.${report}" "$@"
  fi
}

python_ready() { [ -x .venv/bin/python ] || scripts/setup-python.sh; }

cmd_data() {
  [ "$DOCKER" = 0 ] || die "data runs locally only"
  python_ready
  scripts/datasets/fetch.sh "$@"
}

cmd_embed() {
  [ "$DOCKER" = 0 ] || die "embed runs locally only"
  python_ready
  local sets=("$@")
  [ ${#sets[@]} -gt 0 ] || sets=(scifact nfcorpus fiqa hybrid-smoke)
  scripts/datasets/fetch.sh "${sets[@]}"
  for s in "${sets[@]}"; do .venv/bin/python -I scripts/eval/embed_beir.py "$s"; done
  for s in "${sets[@]}"; do
    if [ "$s" = fiqa ]; then
      .venv/bin/python -I scripts/datasets/beir_to_ann.py fiqa # the 768-d ANN set
    fi
  done
  echo "ok: embeddings in data/beir/<set>/emb-bge-base-en-v1.5"
}

[ $# -ge 1 ] || { sed -n '2,28p' "$0"; exit 1; }
command="$1"; shift
DOCKER=0
args=()
for a in "$@"; do
  if [ "$a" = --docker ]; then DOCKER=1; else args+=("$a"); fi
done
set -- ${args[@]+"${args[@]}"}

case "$command" in
  build) maven verify ;;
  package) maven package -DskipTests ;;
  test)
    maven verify
    if [ "$DOCKER" = 1 ]; then
      docker run --rm -v "$PWD":/src -w /src -v vectordb-m2:/root/.m2 "$MAVEN_IMAGE" \
        scripts/test.sh
    else
      scripts/test.sh
    fi
    ;;
  start) cmd_start ;;
  stop) cmd_stop ;;
  status) cmd_status ;;
  logs) cmd_logs ;;
  smoke) cmd_smoke ;;
  e2e) cmd_e2e ;;
  ui) cmd_ui ;;
  ui-dev) cmd_ui_dev ;;
  bench) cmd_bench "$@" ;;
  data) cmd_data "$@" ;;
  embed) cmd_embed "$@" ;;
  -h | --help | help) sed -n '2,28p' "$0" ;;
  *) die "unknown command: $command (run: scripts/run.sh help)" ;;
esac

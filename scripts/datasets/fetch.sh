#!/usr/bin/env bash
# Downloads benchmark datasets into data/ (git-ignored) and converts them.
# Usage: scripts/datasets/fetch.sh [sift-128-euclidean] [glove-100-angular] [scifact] ...
# Default: sift-128-euclidean glove-100-angular scifact. Needs .venv (scripts/setup-python.sh).
# hybrid-smoke copies the hand-built hybrid query set from benchmarks/hybrid-smoke (ADR-0006).
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p data/raw
PY=.venv/bin/python
[ -x "$PY" ] || { echo "run scripts/setup-python.sh first" >&2; exit 1; }

ANN_URL=http://ann-benchmarks.com
BEIR_URL=https://public.ukp.informatik.tu-darmstadt.de/thakur/BEIR/datasets

fetch_ann() {
  local name=$1
  if [ -f "data/$name/meta.json" ]; then echo "skip $name (present)"; return; fi
  curl -fL --retry 3 -o "data/raw/$name.hdf5" "$ANN_URL/$name.hdf5"
  "$PY" -I scripts/datasets/hdf5_to_vecs.py "data/raw/$name.hdf5" "data/$name"
}

fetch_beir() {
  local name=$1
  if [ -f "data/beir/$name/corpus.jsonl" ]; then echo "skip beir/$name (present)"; return; fi
  mkdir -p data/beir
  curl -fL --retry 3 -o "data/raw/$name.zip" "$BEIR_URL/$name.zip"
  unzip -q -o "data/raw/$name.zip" -d data/beir
}

copy_smoke() {
  mkdir -p data/beir
  rm -rf data/beir/hybrid-smoke
  cp -R benchmarks/hybrid-smoke data/beir/hybrid-smoke
  echo "copied beir/hybrid-smoke"
}

sets=("$@")
[ ${#sets[@]} -gt 0 ] || sets=(sift-128-euclidean glove-100-angular scifact)
for s in "${sets[@]}"; do
  case "$s" in
    scifact|nfcorpus|fiqa) fetch_beir "$s" ;;
    hybrid-smoke) copy_smoke ;;
    *) fetch_ann "$s" ;;
  esac
done

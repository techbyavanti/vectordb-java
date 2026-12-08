"""Makes an ANN dataset from BEIR embeddings (plan Phase 2 item 6: the 768-d text-embedding set).

Usage: .venv/bin/python -I scripts/datasets/beir_to_ann.py <dataset> [model slug]

Reads data/beir/<dataset>/emb-<model slug>/ (written by scripts/eval/embed_beir.py). Writes
data/<dataset>-<dim>-<model slug>/ in the AnnDataset layout: the corpus vectors as base.fvecs,
all query vectors as query.fvecs, and meta.json with the cosine metric. There is no
groundtruth.ivecs: the reports compute it with a double-precision brute force.
"""

import json
import shutil
import struct
import sys
from pathlib import Path

DEFAULT_MODEL = "bge-base-en-v1.5"


def fvecs_shape(path):
    size = path.stat().st_size
    with open(path, "rb") as f:
        dim = struct.unpack("<i", f.read(4))[0]
    row = 4 + 4 * dim
    if size % row:
        raise SystemExit(f"{path}: size {size} is not a multiple of {row}")
    return size // row, dim


def main():
    name = sys.argv[1]
    model = sys.argv[2] if len(sys.argv) > 2 else DEFAULT_MODEL
    src = Path("data/beir") / name / ("emb-" + model)
    rows, dim = fvecs_shape(src / "corpus.fvecs")
    queries, qdim = fvecs_shape(src / "queries.fvecs")
    if qdim != dim:
        raise SystemExit(f"query dimension {qdim} differs from corpus dimension {dim}")
    out = Path("data") / f"{name}-{dim}-{model}"
    out.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src / "corpus.fvecs", out / "base.fvecs")
    shutil.copyfile(src / "queries.fvecs", out / "query.fvecs")
    meta = {
        "name": out.name,
        "metric": "cosine",
        "source": f"BEIR {name}, BAAI/{model} via scripts/eval/embed_beir.py",
        "base_rows": rows,
        "query_rows": queries,
        "dim": dim,
    }
    (out / "meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out}: {rows} base rows, {queries} queries, dim {dim}", file=sys.stderr)


if __name__ == "__main__":
    main()

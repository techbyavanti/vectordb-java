"""Embeds a BEIR dataset once, offline, for the hybrid-search evaluation (ADR-0006).

Usage: .venv/bin/python -I scripts/eval/embed_beir.py <dataset> [model]

Reads data/beir/<dataset>/corpus.jsonl and queries.jsonl. Writes, under
data/beir/<dataset>/emb-<model slug>/:
  corpus.fvecs, corpus_ids.txt    one unit-length vector per document ("title text")
  queries.fvecs, query_ids.txt    one unit-length vector per query
  model.txt                       model name, query instruction, and fastembed version

The default model is BAAI/bge-base-en-v1.5 (768 dimensions). Its model card prescribes the
instruction below for short queries that retrieve passages; documents get no instruction.
"""

import json
import struct
import sys
from pathlib import Path

import fastembed
import numpy as np
from fastembed import TextEmbedding

DEFAULT_MODEL = "BAAI/bge-base-en-v1.5"
QUERY_INSTRUCTION = "Represent this sentence for searching relevant passages: "
BATCH = 64


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.strip():
                yield json.loads(line)


def write_fvecs(path, vectors):
    with open(path, "wb") as f:
        for v in vectors:
            f.write(struct.pack("<i", len(v)))
            f.write(np.asarray(v, dtype="<f4").tobytes())


def embed(model, texts):
    out = []
    for i, v in enumerate(model.embed(texts, batch_size=BATCH)):
        v = np.asarray(v, dtype=np.float32)
        out.append(v / np.linalg.norm(v))
        if (i + 1) % 5000 == 0:
            print(f"  {i + 1} / {len(texts)}", file=sys.stderr)
    return out


def main():
    name = sys.argv[1]
    model_name = sys.argv[2] if len(sys.argv) > 2 else DEFAULT_MODEL
    src = Path("data/beir") / name
    out = src / ("emb-" + model_name.split("/")[-1])
    out.mkdir(parents=True, exist_ok=True)
    model = TextEmbedding(model_name)

    docs = list(read_jsonl(src / "corpus.jsonl"))
    doc_texts = [(d.get("title", "") + " " + d.get("text", "")).strip() for d in docs]
    print(f"{name}: {len(docs)} documents", file=sys.stderr)
    write_fvecs(out / "corpus.fvecs", embed(model, doc_texts))
    (out / "corpus_ids.txt").write_text("\n".join(d["_id"] for d in docs) + "\n", encoding="utf-8")

    queries = list(read_jsonl(src / "queries.jsonl"))
    print(f"{name}: {len(queries)} queries", file=sys.stderr)
    write_fvecs(out / "queries.fvecs", embed(model, [QUERY_INSTRUCTION + q["text"] for q in queries]))
    (out / "query_ids.txt").write_text("\n".join(q["_id"] for q in queries) + "\n", encoding="utf-8")

    (out / "model.txt").write_text(
        f"model: {model_name}\nquery instruction: {QUERY_INSTRUCTION}\n"
        f"fastembed: {fastembed.__version__}\n",
        encoding="utf-8",
    )
    print(f"wrote {out}", file=sys.stderr)


if __name__ == "__main__":
    main()

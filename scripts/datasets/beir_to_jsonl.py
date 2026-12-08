"""Writes a BEIR set with its embeddings as JSON Lines for the web UI's Load page (ADR-0011).

Usage: python3 -I scripts/datasets/beir_to_jsonl.py <dataset> [model slug]

Reads data/beir/<dataset>/corpus.jsonl and queries.jsonl, and the embeddings that
scripts/eval/embed_beir.py wrote to data/beir/<dataset>/emb-<model slug>/. Writes:
- data/beir/<dataset>/<dataset>-records.jsonl: one record per document, with the document vector,
  the title and text as the record text, and the title as metadata. Load it into a cosine
  collection whose dim is the embedding size (768 for bge-base-en-v1.5).
- data/beir/<dataset>/<dataset>-queries.jsonl: each query with its vector, to paste into the
  Search page (vector or hybrid mode).
Only the Python standard library is used.
"""

import json
import struct
import sys
from pathlib import Path

DEFAULT_MODEL = "bge-base-en-v1.5"


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.strip():
                yield json.loads(line)


def read_fvecs(path):
    """Yields each vector of an .fvecs file as a list of floats."""
    with open(path, "rb") as f:
        while True:
            head = f.read(4)
            if not head:
                return
            dim = struct.unpack("<i", head)[0]
            yield list(struct.unpack(f"<{dim}f", f.read(4 * dim)))


def read_ids(path):
    return [line.rstrip("\n") for line in open(path, encoding="utf-8") if line.strip()]


def rounded(vector):
    """Six significant digits keep float32 precision closely and halve the file size."""
    return [float(f"{x:.6g}") for x in vector]


def write(out, items):
    count = 0
    with open(out, "w", encoding="utf-8") as f:
        for item in items:
            f.write(json.dumps(item, ensure_ascii=False, separators=(",", ":")))
            f.write("\n")
            count += 1
    return count


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    name = sys.argv[1]
    model = sys.argv[2] if len(sys.argv) > 2 else DEFAULT_MODEL
    base = Path("data/beir") / name
    emb = base / ("emb-" + model)

    docs = {d["_id"]: d for d in read_jsonl(base / "corpus.jsonl")}
    doc_ids = read_ids(emb / "corpus_ids.txt")

    def records():
        for doc_id, vector in zip(doc_ids, read_fvecs(emb / "corpus.fvecs"), strict=True):
            d = docs[doc_id]
            title = d.get("title") or ""
            text = (title + " " + (d.get("text") or "")).strip()  # as BeirDataset.fullText
            yield {"id": doc_id, "vector": rounded(vector), "metadata": {"title": title}, "text": text}

    queries = {q["_id"]: q for q in read_jsonl(base / "queries.jsonl")}
    query_ids = read_ids(emb / "query_ids.txt")

    def query_items():
        for query_id, vector in zip(query_ids, read_fvecs(emb / "queries.fvecs"), strict=True):
            yield {"id": query_id, "text": queries[query_id].get("text", ""), "vector": rounded(vector)}

    n = write(base / f"{name}-records.jsonl", records())
    q = write(base / f"{name}-queries.jsonl", query_items())
    print(f"ok: {n} records in {base / (name + '-records.jsonl')}, {q} queries in {base / (name + '-queries.jsonl')}")


if __name__ == "__main__":
    main()

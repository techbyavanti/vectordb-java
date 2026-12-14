"""Checks search quality through the HTTP API, on a BEIR collection loaded with the web UI.

Usage: python3 -I scripts/eval/http_search_check.py <dataset> [collection] [split]

Needs a running service (VECTORDB_URL, default http://localhost:8080; VECTORDB_API_KEY when the
service has a key) with a collection that holds the records of
data/beir/<dataset>/<dataset>-records.jsonl (scripts/datasets/beir_to_jsonl.py). For every query
of the split (default: test) that has relevance judgments, it searches in the three modes with the
query's precomputed vector and text, and prints:
  P@1        the fraction of queries whose first result is a relevant document
  recall@10  the mean fraction of the relevant documents in the first 10 results
Queries without judgments in the split are skipped (the queries file holds all splits).
Only the Python standard library is used.
"""

import json
import os
import sys
import urllib.request
from pathlib import Path

K = 10


def read_qrels(path):
    relevant = {}
    for line in path.read_text(encoding="utf-8").splitlines()[1:]:
        query_id, doc_id, score = line.split("\t")[:3]
        if int(score) > 0:
            relevant.setdefault(query_id, set()).add(doc_id)
    return relevant


def search(base, key, collection, body):
    headers = {"Content-Type": "application/json"}
    if key:
        headers["X-API-Key"] = key
    request = urllib.request.Request(
        f"{base}/v1/collections/{collection}/search", json.dumps(body).encode(), headers
    )
    with urllib.request.urlopen(request) as response:
        return [hit["id"] for hit in json.load(response)["hits"]]


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    dataset = sys.argv[1]
    collection = sys.argv[2] if len(sys.argv) > 2 else dataset
    split = sys.argv[3] if len(sys.argv) > 3 else "test"
    base = os.environ.get("VECTORDB_URL", "http://localhost:8080")
    key = os.environ.get("VECTORDB_API_KEY", "")
    folder = Path("data/beir") / dataset
    relevant = read_qrels(folder / "qrels" / f"{split}.tsv")
    queries = [
        q
        for q in map(json.loads, open(folder / f"{dataset}-queries.jsonl", encoding="utf-8"))
        if q["id"] in relevant
    ]
    modes = {
        "vector": lambda q: {"mode": "vector", "vector": q["vector"], "k": K},
        "keyword": lambda q: {"mode": "keyword", "text": q["text"], "k": K},
        "hybrid": lambda q: {"mode": "hybrid", "vector": q["vector"], "text": q["text"], "k": K},
    }
    print(f"{dataset} ({split}): {len(queries)} queries with judgments, collection {collection}")
    for mode, body in modes.items():
        first = 0
        recall = 0.0
        for q in queries:
            ids = search(base, key, collection, body(q))
            rel = relevant[q["id"]]
            first += bool(ids) and ids[0] in rel
            recall += len(rel.intersection(ids)) / len(rel)
        print(f"  {mode:8} P@1 {first / len(queries):.3f}  recall@{K} {recall / len(queries):.3f}")


if __name__ == "__main__":
    main()

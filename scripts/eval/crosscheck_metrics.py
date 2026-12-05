"""Checks dev.vectordb.eval.Metrics against pytrec_eval (the trec_eval library that BEIR uses).

1. Builds a BM25 run on a BEIR dataset with bm25s (English stop words, Snowball stemmer, top 100).
2. Scores the run with pytrec_eval and with the Java EvalCli (shaded bench jar).
3. Compares every query and measure. Writes benchmarks/reports/metrics-crosscheck.{json,md}.

Usage: .venv/bin/python -I scripts/eval/crosscheck_metrics.py [dataset]   (default: scifact)
Needs: mvn -B verify (for vectordb-bench/target/benchmarks.jar) and scripts/datasets/fetch.sh scifact.
"""
import json
import platform
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

import bm25s
import pytrec_eval
import Stemmer

ROOT = Path(__file__).resolve().parents[2]
JAR = ROOT / "vectordb-bench/target/benchmarks.jar"
MEASURES = {"ndcg_cut_10": "ndcg_cut.10", "recip_rank": "recip_rank", "recall_100": "recall.100"}
TOLERANCE = 1e-9
# BEIR paper (Thakur et al., 2021), Table 2: BM25 (Elasticsearch) nDCG@10.
PUBLISHED_BM25 = {"scifact": 0.665, "nfcorpus": 0.325, "fiqa": 0.236}


def read_jsonl(path: Path) -> list[dict]:
    with path.open(encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def main() -> int:
    name = sys.argv[1] if len(sys.argv) > 1 else "scifact"
    ds = ROOT / "data/beir" / name
    qrels: dict[str, dict[str, int]] = {}
    for i, line in enumerate((ds / "qrels/test.tsv").read_text(encoding="utf-8").splitlines()):
        if i == 0 or not line.strip():
            continue
        q, d, rel = line.split("\t")
        qrels.setdefault(q, {})[d] = int(rel)

    corpus = read_jsonl(ds / "corpus.jsonl")
    doc_ids = [d["_id"] for d in corpus]
    texts = [(d.get("title", "") + " " + d.get("text", "")).strip() for d in corpus]
    queries = [q for q in read_jsonl(ds / "queries.jsonl") if q["_id"] in qrels]

    stemmer = Stemmer.Stemmer("english")
    retriever = bm25s.BM25()
    retriever.index(bm25s.tokenize(texts, stopwords="en", stemmer=stemmer, show_progress=False), show_progress=False)
    q_tokens = bm25s.tokenize([q["text"] for q in queries], stopwords="en", stemmer=stemmer, show_progress=False)
    results, scores = retriever.retrieve(q_tokens, k=100, show_progress=False)

    run: dict[str, dict[str, float]] = {}
    for qi, q in enumerate(queries):
        run[q["_id"]] = {doc_ids[int(results[qi, j])]: float(scores[qi, j]) for j in range(results.shape[1])}

    out_dir = ROOT / "build/crosscheck"
    out_dir.mkdir(parents=True, exist_ok=True)
    run_file = out_dir / f"{name}-bm25.run"
    with run_file.open("w", encoding="utf-8") as f:
        for q, docs in run.items():
            for rank, (d, s) in enumerate(sorted(docs.items(), key=lambda x: -x[1]), 1):
                f.write(f"{q} Q0 {d} {rank} {s!r} bm25s\n")

    ref = pytrec_eval.RelevanceEvaluator(qrels, set(MEASURES.values())).evaluate(run)
    java = json.loads(subprocess.run(
        ["java", "-cp", str(JAR), "dev.vectordb.eval.EvalCli", str(ds / "qrels/test.tsv"), str(run_file)],
        check=True, capture_output=True, text=True).stdout)

    max_diff = {m: 0.0 for m in MEASURES}
    mismatches = []
    for q, ref_m in ref.items():
        jm = java["per_query"].get(q)
        if jm is None:
            mismatches.append(f"{q}: missing in Java output")
            continue
        for m in MEASURES:
            diff = abs(ref_m[m] - jm[m])
            max_diff[m] = max(max_diff[m], diff)
            if diff > TOLERANCE:
                mismatches.append(f"{q} {m}: pytrec_eval={ref_m[m]} java={jm[m]}")
    if len(ref) != java["queries"]:
        mismatches.append(f"query count: pytrec_eval={len(ref)} java={java['queries']}")

    mean_ref = {m: sum(v[m] for v in ref.values()) / len(ref) for m in MEASURES}
    report = {
        "title": f"Metrics cross-check: Java EvalCli vs pytrec_eval ({name})",
        "generated": datetime.now(timezone.utc).isoformat(),
        "environment": {"python": platform.python_version(), "bm25s": bm25s.__version__, "os": platform.platform()},
        "queries": len(ref),
        "tolerance": TOLERANCE,
        "max_abs_diff": max_diff,
        "mean_pytrec_eval": mean_ref,
        "mean_java": {m: java["mean"][m] for m in MEASURES},
        "java_mrr_10": java["mean"]["mrr_10"],
        "published_bm25_ndcg10": PUBLISHED_BM25.get(name),
        "mismatches": mismatches[:20],
        "pass": not mismatches,
    }
    reports = ROOT / "benchmarks/reports"
    reports.mkdir(parents=True, exist_ok=True)
    (reports / "metrics-crosscheck.json").write_text(json.dumps(report, indent=2) + "\n")
    lines = [f"# {report['title']}", "", f"Generated: {report['generated']}", "",
             f"- Queries: {len(ref)}", f"- Run: bm25s {bm25s.__version__}, English stop words, Snowball stemmer, top 100",
             f"- Tolerance per query and measure: {TOLERANCE}", f"- Result: {'PASS' if report['pass'] else 'FAIL'}", "",
             "| Measure | pytrec_eval mean | Java mean | Max abs diff (per query) |", "|---|---|---|---|"]
    for m in MEASURES:
        lines.append(f"| {m} | {mean_ref[m]:.6f} | {java['mean'][m]:.6f} | {max_diff[m]:.2e} |")
    lines += ["", f"Java MRR@10 (no pytrec_eval equivalent): {java['mean']['mrr_10']:.6f}", ""]
    if name in PUBLISHED_BM25:
        lines.append(f"Reference: the BEIR paper reports BM25 (Elasticsearch) nDCG@10 = {PUBLISHED_BM25[name]} on {name}. "
                     f"This run gives {mean_ref['ndcg_cut_10']:.3f}. The tokenizers differ, so a small gap is expected. "
                     "This number checks that the run is sane; the pass/fail result above checks the metric code.")
    if mismatches:
        lines += ["", "## Mismatches (first 20)", ""] + [f"- {x}" for x in mismatches[:20]]
    (reports / "metrics-crosscheck.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0 if report["pass"] else 1


if __name__ == "__main__":
    sys.exit(main())

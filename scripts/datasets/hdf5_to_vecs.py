"""Converts an ann-benchmarks HDF5 file to the layout read by dev.vectordb.eval.AnnDataset.

Usage: python scripts/datasets/hdf5_to_vecs.py <file.hdf5> <out_dir>

Writes base.fvecs (train), query.fvecs (test), groundtruth.ivecs (neighbors), and meta.json.
"""
import json
import sys
from pathlib import Path

import h5py
import numpy as np

METRICS = {"euclidean": "l2", "angular": "cosine", "dot": "dot", "ip": "dot"}


def write_vecs(path: Path, rows: np.ndarray, dtype) -> None:
    rows = np.ascontiguousarray(rows, dtype=dtype)
    n, d = rows.shape
    out = np.empty((n, d + 1), dtype=np.int32)
    out[:, 0] = d
    out[:, 1:] = rows.view(np.int32)
    out.astype("<i4").tofile(path)


def main() -> None:
    src, out = Path(sys.argv[1]), Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    with h5py.File(src, "r") as f:
        distance = f.attrs["distance"]
        distance = distance.decode() if isinstance(distance, bytes) else str(distance)
        train, test, neighbors = f["train"][:], f["test"][:], f["neighbors"][:]
    write_vecs(out / "base.fvecs", train, "<f4")
    write_vecs(out / "query.fvecs", test, "<f4")
    write_vecs(out / "groundtruth.ivecs", neighbors, "<i4")
    meta = {
        "name": out.name,
        "metric": METRICS[distance],
        "source": "ann-benchmarks " + src.name,
        "base_rows": int(train.shape[0]),
        "query_rows": int(test.shape[0]),
        "dim": int(train.shape[1]),
        "neighbors_per_query": int(neighbors.shape[1]),
    }
    (out / "meta.json").write_text(json.dumps(meta, indent=2) + "\n")
    print(json.dumps(meta))


if __name__ == "__main__":
    main()

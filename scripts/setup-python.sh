#!/usr/bin/env bash
# Creates .venv (Python 3.12) with the tools in scripts/requirements.txt. Needs uv
# (https://github.com/astral-sh/uv); uv downloads Python 3.12 when it is not installed.
set -euo pipefail
cd "$(dirname "$0")/.."
uv venv -q --python 3.12 .venv
uv pip install -q --python .venv/bin/python -r scripts/requirements.txt
echo "ok: .venv ready"

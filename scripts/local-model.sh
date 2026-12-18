#!/bin/bash
# Only use the private offline installation provisioned for this workspace.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ -x .local/inference/bin/ollama && -d .local/inference/models ]] || {
    echo 'The workspace model runtime is absent. See Optional assistance in README.md.' >&2
    exit 1
}
cd .local/inference
export HOME="$PWD/home"
export OLLAMA_MODELS="$PWD/models"
export OLLAMA_HOST=127.0.0.1:11434
export OLLAMA_NO_CLOUD=1
exec ./bin/ollama serve

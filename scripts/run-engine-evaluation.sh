#!/usr/bin/env bash
# Quality evaluation + in-memory engine benchmark (no database needed). Writes docs/benchmark-results/*.md
set -euo pipefail
cd "$(dirname "$0")/.."
mvn -q -DskipTests compile
mkdir -p docs/benchmark-results
java -cp target/classes com.example.reconciler.bench.EvaluationMain 3000 42 docs/benchmark-results/evaluation.md
java -cp target/classes com.example.reconciler.bench.EngineBenchmarkMain docs/benchmark-results/engine-benchmark.md

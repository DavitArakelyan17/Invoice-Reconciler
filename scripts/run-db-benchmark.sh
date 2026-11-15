#!/usr/bin/env bash
# End-to-end benchmark on a CLEAN database. Usage: scripts/run-db-benchmark.sh [clients=10000]
set -euo pipefail
cd "$(dirname "$0")/.."
CLIENTS="${1:-10000}"
docker compose down -v
docker compose up -d --wait
mvn -q -DskipTests package
java -jar target/reconciler-*.jar --spring.profiles.active=benchmark --spring.main.web-application-type=none \
     --benchmark.clients="$CLIENTS" --benchmark.out=docs/benchmark-results/db-benchmark.md

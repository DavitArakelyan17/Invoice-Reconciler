#!/usr/bin/env bash
# Starts PostgreSQL, loads a small synthetic demo dataset (only if the DB is empty) and serves the web UI.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose up -d --wait
mvn -q spring-boot:run -Dspring-boot.run.profiles=demo

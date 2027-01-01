#!/usr/bin/env bash

set -euo pipefail


cd "$(dirname "$0")"

if [ $# -gt 0 ]; then
  export HERALD_TAG="$1";
fi

docker compose -f compose-prod.yaml pull

docker compose -f compose-prod.yaml up -d --wait --remove-orphans

docker compose -f compose-prod.yaml exec -T caddy caddy reload --config /etc/caddy/Caddyfile

docker compose -f compose-prod.yaml ps


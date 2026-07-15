#!/bin/sh
set -e

REGISTRY_URL=${REGISTRY_URL:-http://service-registry:8090/registry/nodes}
SR_HEALTH_URL=${SR_HEALTH_URL:-http://service-registry:8090/actuator/health}
MAX_RETRIES=${SR_WAIT_RETRIES:-30}
RETRY_INTERVAL=${SR_WAIT_INTERVAL:-2}

echo "[wait-for-sr] Waiting for Service Registry at $SR_HEALTH_URL ..."

i=0
until curl -sf "$SR_HEALTH_URL" > /dev/null 2>&1; do
  i=$((i + 1))
  if [ $i -ge $MAX_RETRIES ]; then
    echo "[wait-for-sr] ERROR: Service Registry not ready after $((MAX_RETRIES * RETRY_INTERVAL))s. Exiting."
    exit 1
  fi
  echo "[wait-for-sr] Attempt $i/$MAX_RETRIES - retrying in ${RETRY_INTERVAL}s ..."
  sleep $RETRY_INTERVAL
done

echo "[wait-for-sr] Service Registry is up. Starting application ..."
exec java -jar /app/app.jar "$@"

#!/bin/sh
# Prometheus for DataMine (compose.observability.yml). Writes what Prometheus cannot take from the environment, then
# starts it:
#   - the metrics token (DATAMINE_METRICS_TOKEN), into a file only Prometheus reads, in memory (/run/datamine);
#   - where to read the metrics: the five services over HTTP, or over HTTPS with the installation's certificate
#     authority when DATAMINE_INTERNAL_TLS is on. The registry (discovery-server) answers HTTP only: with HTTPS on
#     it is not read, so that the token is never sent unencrypted.
set -eu

RUN=/run/datamine
RULES=/etc/prometheus/datamine/alerts.yml
CA=/etc/datamine/tls/ca.crt

token="${DATAMINE_METRICS_TOKEN:-}"
if [ "${#token}" -lt 16 ]; then
  echo "Prometheus needs DataMine's metrics token: set DATAMINE_METRICS_TOKEN in .env (openssl rand -hex 32)," >&2
  echo "at least 16 characters, and start DataMine again (docs/SETUP.md, Observability)." >&2
  exit 1
fi
umask 077
printf '%s' "$token" > "$RUN/metrics.token"
unset DATAMINE_METRICS_TOKEN token

case "${DATAMINE_INTERNAL_TLS:-off}" in
  [Oo][Nn] | [Tt][Rr][Uu][Ee] | [Yy][Ee][Ss] | 1) https=1 ;;
  *) https=0 ;;
esac

{
  cat <<EOF
# Written by start.sh when Prometheus starts: change docker/observability/prometheus/start.sh instead.
global:
  scrape_interval: ${DATAMINE_SCRAPE_INTERVAL:-15s}
  evaluation_interval: ${DATAMINE_SCRAPE_INTERVAL:-15s}
rule_files:
  - $RULES
scrape_configs:
  - job_name: datamine
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: $RUN/metrics.token
EOF
  if [ "$https" = 1 ]; then
    cat <<EOF
    scheme: https
    tls_config:
      ca_file: $CA
EOF
  fi
  cat <<EOF
    static_configs:
      - targets: [api-gateway:8080, auth-service:8081, connection-service:8082, schema-service:8083, migration-service:8084]
EOF
  if [ "$https" = 0 ]; then
    cat <<EOF
  - job_name: datamine-registry
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: $RUN/metrics.token
    static_configs:
      - targets: [discovery-server:8761]
EOF
  fi
} > "$RUN/prometheus.yml"

if [ "$https" = 1 ]; then
  # the first service to start makes the certificate authority; Prometheus needs it before reading anything
  waited=0
  while [ ! -s "$CA" ] && [ "$waited" -lt 600 ]; do
    [ "$waited" = 0 ] && echo "Waiting for the services to make the installation's certificate authority ($CA)."
    sleep 2
    waited=$((waited + 2))
  done
  [ -s "$CA" ] || echo "No certificate authority after 10 minutes: the services' metrics cannot be read." >&2
  echo "Reading the services' metrics over HTTPS (the registry's, which answers HTTP only, are not read)."
else
  echo "Reading the services' metrics over HTTP."
fi
exec /bin/prometheus \
  --config.file="$RUN/prometheus.yml" \
  --storage.tsdb.path=/prometheus \
  --storage.tsdb.retention.time="${DATAMINE_METRICS_KEEP:-15d}" \
  "$@"

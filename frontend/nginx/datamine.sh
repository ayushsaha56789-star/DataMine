#!/bin/sh
# Writes the parts of DataMine's nginx site that depend on the container's settings (frontend/nginx/default.conf).
# nginx's image runs it at start, before nginx itself (/docker-entrypoint.d).
#
#   DATAMINE_TLS=on           HTTPS on port 8080; plain HTTP sent there is redirected to HTTPS. The certificate is
#                             yours, tls.crt (with any intermediate certificates after it) and tls.key in
#                             /etc/datamine/own (compose.yml: DATAMINE_TLS_CERTS, by default docker/tls), or else the
#                             installation's, edge.crt and edge.key in /etc/datamine/tls, which DataMine's services
#                             make for DATAMINE_TLS_HOSTS when they start with DATAMINE_TLS=on.
#   DATAMINE_GATEWAY_URL      the API gateway (by default http://api-gateway:8080).
#   DATAMINE_INTERNAL_TLS=on  the gateway answers HTTPS: its certificate is checked against the installation's
#                             certificate authority (/etc/datamine/tls/ca.crt), or DATAMINE_GATEWAY_CA.
set -eu

conf=/etc/nginx/datamine
own=/etc/datamine/own
made=/etc/datamine/tls

say() { echo "datamine: $*"; }
fail() {
  echo "datamine: $*" >&2
  exit 1
}

on() {
  case "$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')" in
    on | true | yes | 1) return 0 ;;
    off | false | no | 0 | '') return 1 ;;
    *) fail "$2 is '$1': set it to on or off" ;;
  esac
}

if on "${DATAMINE_TLS:-}" DATAMINE_TLS; then
  if [ -e "$own/tls.crt" ] || [ -e "$own/tls.key" ]; then
    cert="$own/tls.crt"
    key="$own/tls.key"
  else
    cert="$made/edge.crt"
    key="$made/edge.key"
  fi
  for file in "$cert" "$key"; do
    [ -r "$file" ] || fail "HTTPS needs $file, which this container cannot read. Put your certificate and its key in" \
      "tls.crt and tls.key in DATAMINE_TLS_CERTS (docker/tls), readable by user 101 (nginx), or let DataMine's" \
      "services make one: they need DATAMINE_TLS=on as well."
  done
  cat > "$conf/listen.conf" << EOF
listen 8080 ssl;
http2 on;
ssl_certificate $cert;
ssl_certificate_key $key;
ssl_protocols TLSv1.2 TLSv1.3;
ssl_session_cache shared:datamine_tls:1m;
ssl_session_timeout 1d;
ssl_session_tickets off;
# plain HTTP sent to this port: to the same address over HTTPS
error_page 497 =301 https://\$http_host\$request_uri;
EOF
  say "HTTPS on port 8080 with $cert"
else
  echo 'listen 8080;' > "$conf/listen.conf"
  say "HTTP on port 8080 (DATAMINE_TLS=on for HTTPS)"
fi

gateway="${DATAMINE_GATEWAY_URL:-http://api-gateway:8080}"
if on "${DATAMINE_INTERNAL_TLS:-}" DATAMINE_INTERNAL_TLS; then
  case "$gateway" in http://*) gateway="https://${gateway#http://}" ;; esac
fi
case "$gateway" in
  https://*)
    host="${gateway#https://}"
    host="${host%%/*}"
    host="${host%:*}"
    ca="${DATAMINE_GATEWAY_CA:-$made/ca.crt}"
    [ -r "$ca" ] || fail "The API gateway answers HTTPS, and $ca, the certificate authority to check it against," \
      "cannot be read. Set DATAMINE_GATEWAY_CA to the authority's certificate."
    cat > "$conf/upstream.conf" << EOF
proxy_pass $gateway;
proxy_ssl_verify on;
proxy_ssl_verify_depth 2;
proxy_ssl_trusted_certificate $ca;
proxy_ssl_name $host;
proxy_ssl_server_name on;
proxy_ssl_protocols TLSv1.2 TLSv1.3;
proxy_ssl_session_reuse on;
EOF
    say "API gateway at $gateway, its certificate checked against $ca"
    ;;
  http://*)
    echo "proxy_pass $gateway;" > "$conf/upstream.conf"
    say "API gateway at $gateway"
    ;;
  *) fail "DATAMINE_GATEWAY_URL is '$gateway': it must start with http:// or https://" ;;
esac

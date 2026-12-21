#!/bin/bash
# The image's health check: healthy when the service answers /actuator/health with UP. Plain HTTP with bash alone (the
# image has no curl); with TLS between the services (DATAMINE_INTERNAL_TLS=on) through openssl, which the image has
# for its CA certificates. The certificate is not checked here: this is the service's own port on 127.0.0.1.
port="${SERVER_PORT:-$(cat /app/port)}"
request=$'GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n'
case "${DATAMINE_INTERNAL_TLS:-}" in
  [Oo][Nn] | [Tt][Rr][Uu][Ee] | [Yy][Ee][Ss] | 1)
    printf '%s' "$request" | timeout 4 openssl s_client -quiet -connect "127.0.0.1:$port" 2>/dev/null | grep -q '"UP"'
    exit
    ;;
esac
exec 3<>"/dev/tcp/127.0.0.1/$port" || exit 1
printf '%s' "$request" >&3
grep -q '"UP"' <&3

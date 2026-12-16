#!/usr/bin/env bash
# Runs a command in CI. When it fails, its last output lines become an error annotation, and the output of the
# command in NOTE_ON_FAILURE (logs, container states) a second one: annotations can be read on the run page and
# through the API without signing in, job logs cannot.
#
#   .github/scripts/noted.sh "Start DataMine" scripts/start.sh
title="$1"
shift
out="$(mktemp)"
"$@" 2>&1 | tee "$out"
rc=${PIPESTATUS[0]}
# GitHub workflow commands: one line, with %, CR and LF escaped (awk works the same on Linux and macOS)
escape() { tail -c 3800 | awk 'BEGIN { ORS = "%0A" } { gsub(/%/, "%25"); gsub(/\r/, "%0D"); print }'; }
if [ "$rc" -ne 0 ]; then
  echo "::error title=${title} (exit ${rc})::$(tail -n 70 "$out" | escape)"
  if [ -n "${NOTE_ON_FAILURE:-}" ]; then
    echo "::warning title=${title}, details::$(bash -c "$NOTE_ON_FAILURE" 2>&1 | escape)"
  fi
fi
rm -f "$out"
exit "$rc"

#!/usr/bin/env bash
# Records the TCP traffic on every interface of the runner while tests run (the containers' networks and this
# computer's loopback included), then looks for given texts in it: proof that a secret crossed a network unencrypted,
# or did not. Linux CI runners only (sudo tcpdump).
#
#   .github/scripts/wire.sh start <capture>
#   .github/scripts/wire.sh stop <capture>
#   .github/scripts/wire.sh none <capture> <label>=<text>...    fails if any text is in the capture
#   .github/scripts/wire.sh some <capture> <label>=<text>...    fails if any text is not in it
#
# A text split over two TCP segments would be missed, so the texts are short: the start of a token ("Bearer ey"),
# a cookie's name, a password.
set -uo pipefail
action="$1" capture="$2"
shift 2

case "$action" in
  start)
    command -v tcpdump >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq tcpdump >/dev/null; }
    sudo tcpdump -i any -s 0 -U -w "$capture" tcp >/dev/null 2>"$capture.log" &
    echo $! >"$capture.pid"
    sleep 3
    sudo kill -0 "$(cat "$capture.pid")" || { cat "$capture.log"; exit 1; }
    echo "recording to $capture"
    ;;
  stop)
    sudo kill -INT "$(cat "$capture.pid")"
    sleep 3
    sudo chmod a+r "$capture"
    echo "recorded $(du -h "$capture" | cut -f1): $(tail -n 3 "$capture.log" | tr '\n' ' ')"
    ;;
  none | some)
    failed=0
    for marker in "$@"; do
      label="${marker%%=*}" text="${marker#*=}"
      [ -n "$text" ] || { echo "FAIL  $label: no text to look for"; failed=1; continue; }
      count="$(grep -c -a -F -- "$text" "$capture" || true)"
      if [ "$action" = none ] && [ "$count" -gt 0 ]; then
        echo "FAIL  $label crossed a network unencrypted ($count places)"
        failed=1
      elif [ "$action" = some ] && [ "$count" -eq 0 ]; then
        echo "FAIL  $label is not in the capture"
        failed=1
      else
        echo "PASS  $label: $([ "$action" = none ] && echo "not in the capture" || echo "in the capture ($count places)")"
      fi
    done
    exit "$failed"
    ;;
  *)
    echo "usage: wire.sh start|stop|none|some <capture> [label=text...]" >&2
    exit 2
    ;;
esac

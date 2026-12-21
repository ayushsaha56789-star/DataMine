#!/usr/bin/env bash
# Records the TCP traffic on every interface of the runner while tests run (the containers' networks and this
# computer's loopback included), then looks for given texts in it: proof that a secret crossed a network unencrypted,
# or did not. Linux CI runners only (sudo tcpdump). What it finds becomes an annotation on the run.
#
#   .github/scripts/wire.sh start <capture>
#   .github/scripts/wire.sh stop <capture>
#   .github/scripts/wire.sh none <capture> <label>=<text>...    fails if any text is in the capture
#   .github/scripts/wire.sh some <capture> <label>=<text>...    fails if any text is not in it
#
# A text split over two TCP segments would be missed, so the texts are short: the start of a token ("Bearer ey"),
# a cookie's name, a password. The capture's name must end in .pcap (tcpdump's AppArmor profile).
set -uo pipefail
action="$1" capture="$2"
shift 2

case "$action" in
  start)
    command -v tcpdump >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq tcpdump >/dev/null; }
    rm -f "$capture" "$capture.log"
    # --immediate-mode: each packet is written as it comes. Without it libpcap hands packets over in blocks, and the
    # last block (the requests just before the stop) is lost when tcpdump stops.
    # -Z root: tcpdump keeps its rights instead of becoming the user tcpdump, so it may write here. Its messages go
    # through a pipe (AppArmor would close a log file it may not write to). Nothing it leaves running holds this
    # script's output, or whoever reads that output (noted.sh) would wait for tcpdump to end.
    sudo tcpdump -i any -s 0 -U --immediate-mode -Z root -w "$capture" tcp </dev/null >/dev/null \
      2> >(exec cat >"$capture.log" 2>/dev/null) &
    echo $! >"$capture.pid"
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      [ -e "$capture" ] && break
      sleep 1
    done
    sleep 2
    if ! sudo kill -0 "$(cat "$capture.pid")" 2>/dev/null || [ ! -e "$capture" ]; then
      echo "tcpdump did not start: $(cat "$capture.log" 2>/dev/null)"
      exit 1
    fi
    echo "recording to $capture"
    ;;
  stop)
    pid="$(cat "$capture.pid")"
    sleep 2 # the last packets reach tcpdump
    # TERM, not INT: a command started in the background by a script ignores INT
    sudo kill -TERM "$pid" 2>/dev/null || true
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      sudo kill -0 "$pid" 2>/dev/null || break
      sleep 1
    done
    sudo kill -0 "$pid" 2>/dev/null && sudo kill -9 "$pid"
    sudo chmod a+r "$capture"
    packets="$(tcpdump -r "$capture" -nn 2>/dev/null | wc -l)"
    http="$(grep -c -a -F 'HTTP/1.1' "$capture" || true)"
    said="$(tr '\n' ' ' <"$capture.log" 2>/dev/null)"
    echo "::notice title=Recording ${capture}::${packets} TCP packets, $(du -h "$capture" | cut -f1), ${http} lines with HTTP/1.1. tcpdump: ${said}"
    if [ "$packets" -eq 0 ]; then
      echo "nothing was recorded"
      exit 1
    fi
    ;;
  none | some)
    failed=0 report=""
    for marker in "$@"; do
      label="${marker%%=*}" text="${marker#*=}"
      if [ -z "$text" ]; then
        line="FAIL  $label: no text to look for"
        failed=1
      else
        count="$(grep -c -a -F -- "$text" "$capture" || true)"
        if [ "$action" = none ] && [ "$count" -gt 0 ]; then
          line="FAIL  $label crossed a network unencrypted ($count places)"
          failed=1
        elif [ "$action" = some ] && [ "$count" -eq 0 ]; then
          line="FAIL  $label is not in the capture"
          failed=1
        elif [ "$action" = none ]; then
          line="PASS  $label: not in the capture"
        else
          line="PASS  $label: in the capture ($count places)"
        fi
      fi
      echo "$line"
      report="${report}${line}%0A"
    done
    if [ "$failed" -eq 0 ]; then
      echo "::notice title=${capture} - ${action} of the texts::${report}"
    else
      echo "::error title=${capture} - ${action} of the texts::${report}"
    fi
    exit "$failed"
    ;;
  *)
    echo "usage: wire.sh start|stop|none|some <capture> [label=text...]" >&2
    exit 2
    ;;
esac

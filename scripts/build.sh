#!/usr/bin/env bash
# Build DataMine: the backend jars (Maven wrapper, no Maven install needed) and the UI bundle.
#
#   scripts/build.sh              backend and UI
#   scripts/build.sh --backend    backend only        scripts/build.sh --ui    UI only
#   scripts/build.sh --tests      also run the backend tests (mvnw verify instead of package)
set -euo pipefail
source "$(dirname "$0")/lib.sh"

do_backend=1 do_ui=1 tests=0
for arg in "$@"; do
  case "$arg" in
    --backend) do_ui=0 ;;
    --ui) do_backend=0 ;;
    --tests) tests=1 ;;
    -h | --help)
      sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *) die "Unknown option: $arg (see --help)" ;;
  esac
done

if [ "$do_backend" = 1 ]; then
  title "Backend (Java 21, Maven wrapper)"
  [ "$(java_major)" -ge 21 ] || die "Java 21 or later is needed (found: $(java_major)). Run scripts/check.sh."
  goal=package
  [ "$tests" = 1 ] && goal=verify
  flags=(-B -ntp)
  [ "$tests" = 1 ] || flags+=(-DskipTests)
  info "backend/mvnw ${flags[*]} $goal"
  (cd "$ROOT/backend" && ./mvnw "${flags[@]}" "$goal")
  for entry in "${SERVICES[@]}"; do
    name="$(svc_name "$entry")"
    jar="$(jar_for "$name")" || die "$name: no jar after the build"
    ok "$name  ${C_DIM}${jar#"$ROOT"/}${C_0}"
  done
fi

if [ "$do_ui" = 1 ]; then
  title "UI (Angular 22)"
  node_can_build_ui || die "Node.js 22.22+, 24.15+ or 26+ is needed to build the UI (found: $(node --version 2>/dev/null || echo none)). Run scripts/check.sh."
  cd "$ROOT/frontend"
  if [ ! -d node_modules ] || [ package-lock.json -nt node_modules/.package-lock.json ]; then
    info "npm ci"
    npm ci --no-audit --no-fund
  fi
  info "npm run build"
  npm run build
  [ -f "$UI_DIST/index.html" ] || die "the UI build did not produce $UI_DIST/index.html"
  ok "UI bundle  ${C_DIM}${UI_DIST#"$ROOT"/}${C_0}"
fi

title "Done"
info "Start everything with scripts/start.sh"

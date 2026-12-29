#!/usr/bin/env bash
# Opens the packaged terminal Rustify as a person would: as a service that takes orders and, where there is `script` to
# make a terminal, drawn. A package that lacks a library builds as well as one that does not.
#
#   ./gradlew -Prustify.desktop=true :terminalApp:terminalPackage
#   tools/terminal/try-package.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
home="$PWD/terminalApp/build/terminal/rustify-tui"
export RUSTIFY_PORTABLE_DIR; RUSTIFY_PORTABLE_DIR="$(mktemp -d)"
windows=; case "$(uname -s)" in MINGW*|MSYS*) windows=1; RUSTIFY_PORTABLE_DIR="$(cygpath -w "$RUSTIFY_PORTABLE_DIR")" ;; esac
tui() { if [ -n "$windows" ]; then "$home/rustify-tui.cmd" "$@"; else "$home/rustify-tui" "$@"; fi; }
fail() { echo "FAILED: $1" >&2; cat "$log" >&2; exit 1; }
log="$(mktemp)"

tui --version | tee "$log"
grep -q 'rustify-tui [0-9]' "$log" || fail "no version"
code=0; tui status > "$log" 2>&1 || code=$?
[ "$code" = 2 ] || fail "an order with nobody there should end in 2, and ended in $code"

# With exec, or it is a shell that is told to end below and not the program.
if [ -n "$windows" ]; then tui --background > "$log" 2>&1 & else (exec "$home/rustify-tui" --background) > "$log" 2>&1 & fi
service=$!
said=
for _ in $(seq 40); do
  if said="$(tui status 2>&1)"; then break; fi
  kill -0 $service 2>/dev/null || fail "the service closed"
  sleep 1
done
echo "status: $said"
tui status --json | grep -q '"playing"' || fail "no status"
tui volume 30 > /dev/null || fail "no volume"
echo "ok, as a service"
if [ -n "$windows" ]; then
  powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | ? { \$_.CommandLine -match 'terminal.MainKt --background' } | % { Stop-Process -Id \$_.ProcessId -Force }"
else
  kill $service
fi
wait $service 2>/dev/null || true

if command -v script > /dev/null; then
  screen="$(mktemp)"
  drawn=0
  export TERM=xterm-256color COLORTERM=truecolor; unset NO_COLOR
  if [ "$(uname -s)" = Darwin ]; then
    (sleep 15; printf 5; sleep 1; printf q; sleep 5) | script -q "$screen" "$home/rustify-tui" > /dev/null || drawn=$?
  else
    (sleep 15; printf 5; sleep 1; printf q; sleep 5) | script -qec "$home/rustify-tui" "$screen" > /dev/null || drawn=$?
  fi
  cp "$screen" "$log"
  [ "$drawn" = 0 ] || fail "drawn, it ended in $drawn"
  grep -q $'\033\[?1049h' "$screen" || fail "it drew nothing"
  grep -q 'Rustify' "$screen" || fail "there is no player on the screen"
  # The last it does is to give the terminal back.
  grep -q $'\033\[?1049l' "$screen" || fail "the terminal was left as it was drawn on"
  echo "ok, drawn"
fi

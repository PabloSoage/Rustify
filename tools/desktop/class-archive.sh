#!/usr/bin/env bash
# Opens the packaged app once and leaves beside it the classes it needed, already parsed, for Java to map at every start:
# a third less of processor and 20 MB less (measured on Linux with Java 25). Called by :desktopApp:createDistributable
# where the package carries a Java of its own (RUSTIFY_RUNTIME_JDK).
#
#   class-archive.sh <folder with Rustify or Rustify.app>          writes it
#   class-archive.sh --check <folder with Rustify or Rustify.app>  fails unless a start uses it
set -euo pipefail
check=; [ "$1" = --check ] && { check=1; shift; }
here="$(cd "$1" && pwd)"
if [ -d "$here/Rustify.app" ]; then
  app="$here/Rustify.app/Contents/app" run="$here/Rustify.app/Contents/MacOS/Rustify"
else
  app="$here/Rustify/lib/app" run="$here/Rustify/bin/Rustify"
fi
archive="$app/rustify.jsa"
option='java-options=-XX:SharedArchiveFile=$APPDIR/rustify.jsa'
home="$(mktemp -d)"
trap 'rm -rf "$home"' EXIT

# $1: options for Java. It closes by itself; one that hangs is not waited for.
open() {
  local screen=()
  [ "$(uname -s)" = Linux ] && [ -z "${DISPLAY:-}" ] && screen=(xvfb-run -a)
  RUSTIFY_PORTABLE_DIR="$home" JAVA_TOOL_OPTIONS="$1" ${screen[@]+"${screen[@]}"} "$run" > "$home/said.txt" 2>&1 &
  local pid=$! left=180
  while kill -0 "$pid" 2>/dev/null; do
    sleep 1; left=$((left - 1))
    [ "$left" -gt 0 ] || { kill -9 "$pid"; echo "It did not close" >&2; tail -40 "$home/said.txt" >&2; return 1; }
  done
}

if [ -n "$check" ]; then
  open "-Drustify.archive=10 -Xlog:class+load:file=$home/classes.txt" || exit 1
  shared="$(grep -c 'shared objects file (top)' "$home/classes.txt" || true)"
  echo "$here: $shared classes of $(wc -l < "$home/classes.txt") from the archive"
  [ "$shared" -gt 2000 ] || { tail -20 "$home/said.txt" >&2; exit 1; }
  exit 0
fi

grep -vF "$option" "$app/Rustify.cfg" > "$home/cfg"
cat "$home/cfg" > "$app/Rustify.cfg"
rm -f "$archive"
# Java compares the jars' dates with the ones written down, and jpackage dates again what it copies into a package.
[ -z "${SOURCE_DATE_EPOCH:-}" ] || python3 -c 'import os, sys
for jar in sys.argv[2:]: os.utime(jar, (int(sys.argv[1]),) * 2)' "$SOURCE_DATE_EPOCH" "$app"/*.jar
open "-Drustify.archive=20 -XX:ArchiveClassesAtExit=$archive" || exit 1
[ -s "$archive" ] || { echo "No archive was written" >&2; tail -40 "$home/said.txt" >&2; exit 1; }
printf '\n%s\n' "$option" >> "$app/Rustify.cfg"
# A Mac runs nothing whose signature does not match, not even an unsigned developer's.
[ "$(uname -s)" = Darwin ] && codesign --force --sign - --preserve-metadata=entitlements,flags "$here/Rustify.app"
echo "$(du -h "$archive" | cut -f1) $archive"

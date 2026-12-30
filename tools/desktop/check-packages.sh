#!/usr/bin/env bash
# Fails when what was packaged cannot start: the app folder and the packages made from it must carry
# the core and the sign-in window. 5.8.1 to 5.8.3 left for Linux without either (#4), with a green
# build and a package only a little smaller.
#
#   ./gradlew -Prustify.desktop=true :desktopApp:createDistributable :desktopApp:packageDistributionForCurrentOS
#   tools/desktop/check-packages.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
bin=desktopApp/build/compose/binaries/main

case "$(uname -s)" in
  Linux) core=libcore_engine.so login=rustify-login ;;
  Darwin) core=libcore_engine.dylib login=rustify-login ;;
  *) core=core_engine.dll login=rustify-login.exe ;;
esac

# $1: what is being looked at; stdin: the paths in it.
has_both() {
  local list; list="$(cat)"
  for name in "$core" "$login"; do
    grep -q "resources/$name\$" <<< "$list" || { echo "MISSING $name in $1" >&2; exit 1; }
  done
  echo "ok $1"
}

(cd "$bin/app" && find . -type f -size +100k) | has_both "$bin/app"
for deb in "$bin"/deb/*.deb; do [ -e "$deb" ] && dpkg-deb -c "$deb" | has_both "$deb"; done
for rpm in "$bin"/rpm/*.rpm; do [ -e "$rpm" ] && rpm -qlp "$rpm" 2>/dev/null | has_both "$rpm"; done
for dmg in "$bin"/dmg/*.dmg; do
  [ -e "$dmg" ] || continue
  mount="$(mktemp -d)"
  # The licence is shown before mounting; yes answers it.
  yes 2>/dev/null | PAGER=cat hdiutil attach -nobrowse -readonly -mountpoint "$mount" "$dmg" > /dev/null || true
  find "$mount" -type f -size +100k | has_both "$dmg"
  hdiutil detach "$mount" > /dev/null || true
done
# And that what comes out of a package still uses the archive of classes, where there is one.
if [ -n "${RUSTIFY_RUNTIME_JDK:-}" ]; then
  tools/desktop/class-archive.sh --check "$bin/app"
  for package in "$bin"/deb/*.deb "$bin"/rpm/*.rpm; do
    [ -e "$package" ] || continue
    out="$(mktemp -d)"
    case "$package" in
      *.deb) dpkg-deb -x "$package" "$out" ;;
      *) (package="$(realpath "$package")"; cd "$out"; rpm2cpio "$package" | cpio -idm --quiet) ;;
    esac
    mv "$out"/opt/rustify "$out/Rustify"
    tools/desktop/class-archive.sh --check "$out"
  done
  for dmg in "$bin"/dmg/*.dmg; do
    [ -e "$dmg" ] || continue
    mount="$(mktemp -d)"
    yes 2>/dev/null | PAGER=cat hdiutil attach -nobrowse -readonly -mountpoint "$mount" "$dmg" > /dev/null || true
    tools/desktop/class-archive.sh --check "$mount"
    hdiutil detach "$mount" > /dev/null || true
  done
fi
exit 0

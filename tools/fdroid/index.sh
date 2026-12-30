#!/usr/bin/env bash
# The index of Rustify's own F-Droid repository, signed at home like the APKs (Linux or WSL, with uv, a JDK and node).
#   FDROID_KEYSTORE=key.p12 FDROID_PASS_FILE=pass.txt tools/fdroid/index.sh <folder with the APKs> [<another version's folder>]
# It leaves in site/fdroid/repo everything but the APKs, which the web page's workflow takes from the releases (apks.mjs).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
site="$here/../../site/fdroid"
FDROID_KEYSTORE="$(realpath "$FDROID_KEYSTORE")"; FDROID_PASS="$(cat "$FDROID_PASS_FILE")"
export FDROID_KEYSTORE FDROID_PASS
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
cp -r "$here/config.yml" "$here/metadata" "$here/icon.png" "$work/"
chmod 600 "$work/config.yml"
mkdir -p "$work/repo"
# The watch's APK has the phone's package name and a lower version: the phone would be offered it.
for from in "$@"; do cp "$from"/Rustify-*-android-*.apk "$work/repo/"; done
(cd "$work" && uvx --from fdroidserver==2.4.6 fdroid update --use-date-from-apk)
rm -f "$work"/repo/*.apk; rm -rf "$work/repo/status"
rm -rf "$site"; mkdir -p "$site"; cp -r "$work/repo" "$site/repo"

#!/usr/bin/env bash
# Gives the jars inside a .dmg the date they had when the archive of classes was written (class-archive.sh): jpackage dates
# again what it copies, and Java turns the archive down. The image is read only, so what changes goes to a file beside it
# (-shadow) and both are made into one. The licence shown on opening is part of what is converted.
#
#   SOURCE_DATE_EPOCH=… dmg-dates.sh <file.dmg>
set -euo pipefail
dmg="$1"
work="$(mktemp -d)"
trap 'hdiutil detach "$work/mount" > /dev/null 2>&1 || true; rm -rf "$work"' EXIT
mkdir "$work/mount"
licence() { hdiutil imageinfo "$1" | grep 'Software License Agreement'; }
before="$(licence "$dmg")"
yes 2>/dev/null | PAGER=cat hdiutil attach -nobrowse -owners on -shadow "$work/changes" -mountpoint "$work/mount" "$dmg" > /dev/null || true
python3 -c 'import glob, os, sys
jars = glob.glob(sys.argv[2] + "/*.app/Contents/app/*.jar")
assert jars, "no jars in the image"
for jar in jars: os.utime(jar, (int(sys.argv[1]),) * 2)' "$SOURCE_DATE_EPOCH" "$work/mount"
hdiutil detach "$work/mount" > /dev/null
hdiutil convert "$dmg" -shadow "$work/changes" -format UDZO -imagekey zlib-level=9 -o "$work/new.dmg" > /dev/null
[ "$(licence "$work/new.dmg")" = "$before" ] || { echo "The licence was lost: $before" >&2; exit 1; }
mv "$work/new.dmg" "$dmg"

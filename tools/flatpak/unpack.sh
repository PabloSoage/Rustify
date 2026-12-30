#!/usr/bin/env bash
# Puts the Flatpak repository in the built page, taken from the release that site/flatpak/repo.sha256 names.
#   tools/flatpak/unpack.sh <folder of the built page> <folder to keep it in>        (asks through gh)
set -euo pipefail
page="$1/flatpak"; mkdir -p "$2"; kept="$(realpath "$2")"; sums="$(realpath "$page/repo.sha256")"
name="$(awk '{print $2}' "$sums")"
[[ "$name" =~ ^rustify-([0-9]+\.[0-9]+\.[0-9]+-beta)-flatpak-repo\.tar$ ]] || { echo "Not one of ours: $name"; exit 1; }
tag="v${BASH_REMATCH[1]}"
if ! (cd "$kept" && sha256sum --status -c "$sums"); then
  rm -f "$kept"/*.tar
  gh release download "$tag" --repo PabloSoage/Rustify --clobber -D "$kept" -p "$name"
  (cd "$kept" && sha256sum -c "$sums")
fi
tar -C "$page" -xf "$kept/$name"

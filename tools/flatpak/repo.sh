#!/usr/bin/env bash
# Rustify's own Flatpak repository, signed at home like the APKs (Linux or WSL, with flatpak, ostree and gnupg).
#   FLATPAK_KEY=key.asc FLATPAK_PASS_FILE=pass.txt tools/flatpak/repo.sh <tag> <folder with the .flatpak files> <where to leave the repository>
# It leaves one file to attach to the release, and in site/flatpak what names it, for unpack.sh.
set -euo pipefail
tag="$1"; from="$(realpath "$2")"; out="$(realpath "$3")"
here="$(cd "$(dirname "$0")" && pwd)"; site="$here/../../site/flatpak"
app=io.github.pablosoage.Rustify; page=https://pablosoage.github.io/Rustify
work="$(mktemp -d)"; export GNUPGHOME="$work/gnupg"
trap 'gpgconf --kill gpg-agent || true; rm -rf "$work"' EXIT
mkdir -m 700 "$GNUPGHOME"
echo allow-preset-passphrase > "$GNUPGHOME/gpg-agent.conf"
gpg --batch --quiet --pinentry-mode loopback --passphrase-file "$FLATPAK_PASS_FILE" --import "$FLATPAK_KEY"
id="$(gpg --list-secret-keys --with-colons | awk -F: '$1=="fpr"{print $10; exit}')"
grip="$(gpg --list-secret-keys --with-colons --with-keygrip | awk -F: '$1=="grp"{print $10; exit}')"
"$(gpgconf --list-dirs libexecdir)/gpg-preset-passphrase" --preset "$grip" < "$FLATPAK_PASS_FILE"

ostree init --repo="$work/repo" --mode=archive-z2
for bundle in "$from"/*.flatpak; do
  flatpak build-import-bundle --gpg-sign="$id" --gpg-homedir="$GNUPGHOME" "$work/repo" "$bundle"
done
flatpak build-update-repo --title=Rustify --homepage="$page/" --default-branch=stable \
  --gpg-sign="$id" --gpg-homedir="$GNUPGHOME" "$work/repo"
ostree refs --repo="$work/repo"
rm -rf "$work/repo/tmp" "$work/repo/.lock"
name="rustify-${tag#v}-flatpak-repo.tar"
tar -C "$work" --sort=name --owner=0 --group=0 --numeric-owner -cf "$out/$name" repo

mkdir -p "$site"
key="$(gpg --export "$id" | base64 -w0)"
printf '%s  %s\n' "$(sha256sum "$out/$name" | cut -d' ' -f1)" "$name" > "$site/repo.sha256"
cat > "$site/rustify.flatpakrepo" <<END
[Flatpak Repo]
Title=Rustify
Url=$page/flatpak/repo/
Homepage=$page/
Comment=A music player for every device
GPGKey=$key
END
cat > "$site/rustify.flatpakref" <<END
[Flatpak Ref]
Name=$app
Branch=stable
Title=Rustify
Url=$page/flatpak/repo/
SuggestRemoteName=rustify
Homepage=$page/
IsRuntime=false
RuntimeRepo=https://dl.flathub.org/repo/flathub.flatpakrepo
GPGKey=$key
END
ls -lh "$out/$name"; echo "key $id"

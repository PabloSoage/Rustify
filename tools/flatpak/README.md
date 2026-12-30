# Rustify's own Flatpak repository

`https://pablosoage.github.io/Rustify/flatpak/repo`. It carries the release's own packages for x64 and arm64: nothing is built again.
The runtime (GNOME's) comes from Flathub.

- `packages.yml` makes and opens `Rustify.flatpak` for each processor, on every release.
- `repo.sh` joins them and signs them with a key that never leaves the owner's computer. It leaves one `.tar` to attach to the
  release, and in `site/flatpak` its SHA-256, the `.flatpakrepo` and the `.flatpakref`: commit those **after** attaching the file.
- `unpack.sh` runs when the web page is published: it takes the file from the release, checks it and unpacks it.

GitHub Pages holds 1 GB, shared with the F-Droid repository: one version of this one at a time.

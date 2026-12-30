# Rustify's own F-Droid repository

`https://pablosoage.github.io/Rustify/fdroid/repo`, a catalogue for F-Droid's app and others like it (Droid-ify, Neo Store). It
offers the APKs of the GitHub releases, with their own signature: nothing is built again.

- `index.sh` makes the index and signs it with a key of its own, which never leaves the owner's computer. Run it after signing a
  release's APKs, and commit what it leaves in `site/fdroid`.
- `apks.mjs` runs when the web page is published: it takes the APKs that the index names from the releases and checks them.
- `metadata/` has the texts, the pictures and, in `changelogs/<versionCode>.txt`, what is new (500 characters). A new version also
  goes in `CurrentVersion`, `CurrentVersionCode` and `Builds` of the `.yml`.

GitHub Pages holds 1 GB, and a version is 170 MB: two or three at most. The watch's APK stays out.

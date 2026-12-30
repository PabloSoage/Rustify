# Packages for other people's stores

`recipes.py` writes, from a published version and its `SHA256SUMS.txt`, the recipe of each store. `.github/workflows/packages.yml`
runs it on every release, builds and opens each package, and publishes only where a key was left for it.

| Store | Folder | What publishes it |
|---|---|---|
| AUR (`rustify-bin`) | `templates/aur` | secret `AUR_SSH_KEY` |
| Snap (`rustify`) | `templates/snap` | secret `SNAPCRAFT_STORE_CREDENTIALS` |
| Chocolatey (`rustify`) | `templates/chocolatey` | secret `CHOCOLATEY_API_KEY` |
| winget (`PabloSoage.Rustify`) | `templates/winget` | secret `WINGET_TOKEN` (a pull request to microsoft/winget-pkgs) |
| PyPI (`rustify-server`) | `templates/pip` | variable `PUBLISH_PYPI` = `true`, and this workflow named on PyPI as a trusted publisher |
| Flatpak | `templates/flatpak` | the owner, in [a repository of its own](../flatpak/README.md); Flathub takes a pull request |
| Nix | `nix`, `/flake.nix` | nothing: `nix run github:PabloSoage/Rustify` |

They all carry the packages of the release, not a build of their own.

In the folder of the app the recipes turn the file `portable` into `store`: with it the app keeps its data where the system says and does
not offer the package of the release.

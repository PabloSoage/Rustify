#!/usr/bin/env python3
"""Writes the packages' recipes of a published version: AUR, Nix, Flatpak, Snap, winget, Chocolatey and PyPI.

    gh release download v6.3.0-beta -p SHA256SUMS.txt -D sums
    python tools/packages/recipes.py v6.3.0-beta sums/SHA256SUMS.txt out [--wheels <folder with the server's .tar.gz>]

Nothing is published here: each folder of `out` is what goes to its own repository. The Nix one is in this repository
(flake.nix), so its hashes are written where it reads them.
"""
import base64, datetime, hashlib, io, json, pathlib, re, sys, tarfile, zipfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
REPO = "https://github.com/PabloSoage/Rustify"
# What pip calls each machine. The first two are linked statically: they run on any Linux.
WHEELS = {
    "linux-x86_64": "py3-none-manylinux_2_17_x86_64.manylinux2014_x86_64.musllinux_1_1_x86_64",
    "linux-aarch64": "py3-none-manylinux_2_17_aarch64.manylinux2014_aarch64.musllinux_1_1_aarch64",
    "linux-armv7": "py3-none-manylinux_2_35_armv7l",
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def main():
    args = sys.argv[1:]
    wheels = None
    if "--wheels" in args:
        at = args.index("--wheels")
        wheels = pathlib.Path(args[at + 1])
        del args[at:at + 2]
    tag, sums, out = args[0], pathlib.Path(args[1]), pathlib.Path(args[2])
    version = re.fullmatch(r"v(\d+\.\d+\.\d+)-beta", tag)[1]
    hashes = {name: digest for digest, name in (line.split(maxsplit=1) for line in sums.read_text().splitlines() if line.strip())}

    def file(end):
        found = [n for n in hashes if re.fullmatch(rf"[Rr]ustify-{re.escape(tag[1:])}-{re.escape(end)}", n)]
        if len(found) != 1:
            sys.exit(f"{end}: {found or 'not in ' + str(sums)}")
        return found[0]

    def fill(text):
        def one(m):
            what, _, of = m[1].partition(" ")
            return {
                "version": lambda: version, "tag": lambda: tag, "date": lambda: datetime.date.today().isoformat(),
                "license": lambda: sha((ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n")),
                "file": lambda: file(of), "url": lambda: f"{REPO}/releases/download/{tag}/{file(of)}",
                "sha256": lambda: hashes[file(of)], "SHA256": lambda: hashes[file(of)].upper(),
                "sha256of": lambda: sha((HERE / "templates" / of).read_bytes().replace(b"\r\n", b"\n")),
            }[what]()
        return re.sub(r"\{\{(.+?)\}\}", one, text)

    def write(path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")

    for source in sorted((HERE / "templates").rglob("*")):
        rel = source.relative_to(HERE / "templates")
        if source.is_file() and rel.parts[0] not in ("linux", "pip"):
            write(out / rel, fill(source.read_text(encoding="utf-8")))
    write(out / "aur/rustify.desktop", (HERE / "templates/linux/rustify.desktop").read_text(encoding="utf-8"))
    write(out / "aur/.SRCINFO", srcinfo((out / "aur/PKGBUILD").read_text(encoding="utf-8")))
    nix = {"version": version, "tag": tag}
    for system, end in {"x86_64-linux": "linux-x86_64-portable.tar.gz", "aarch64-linux": "linux-aarch64-portable.tar.gz"}.items():
        nix[system] = {"url": fill("{{url " + end + "}}"), "sha256": hashes[file(end)]}
    write(HERE / "nix/release.json", json.dumps(nix, indent=2) + "\n")
    if wheels:
        for machine, platform in WHEELS.items():
            name = f"rustify-server-{tag[1:]}-{machine}.tar.gz"
            data = (wheels / name).read_bytes()
            if sha(data) != hashes[name]:
                sys.exit(f"{name} is not the one published")
            wheel(out / "pip", version, platform, data)
    print(f"{version}: {', '.join(sorted(p.name for p in out.iterdir()))}")


def srcinfo(pkgbuild):
    """What the AUR reads instead of running the PKGBUILD."""
    value = lambda key: re.search(rf"^{key}=(.*)$", pkgbuild, re.M)[1]
    url = value("url").strip("'")
    items = lambda key: [a or b or c for a, b, c in re.findall(r"'([^']*)'|\"([^\"]*)\"|(\S+)", value(key).strip("()"))]
    text = lambda key: value(key).strip("'")
    lines = [f"pkgbase = {text('pkgname')}"]
    lines += [f"\t{k} = {text(k)}" for k in ("pkgdesc", "pkgver", "pkgrel", "url")]
    for key in ("arch", "license", "depends", "optdepends", "provides", "conflicts", "options", "source", "sha256sums",
                "source_x86_64", "sha256sums_x86_64", "source_aarch64", "sha256sums_aarch64"):
        lines += [f"\t{key} = {item.replace('$url', url)}" for item in items(key)]
    return "\n".join(lines) + f"\n\npkgname = {text('pkgname')}\n"


def wheel(folder, version, platform, server):
    """A wheel is a zip with a list of what it carries."""
    folder.mkdir(parents=True, exist_ok=True)
    info = f"rustify_server-{version}.dist-info"
    files = []
    pip = HERE / "templates/pip"
    for name in ("__init__.py", "__main__.py"):
        files.append((f"rustify_server/{name}", (pip / "rustify_server" / name).read_bytes().replace(b"\r\n", b"\n"), 0o644))
    with tarfile.open(fileobj=io.BytesIO(server)) as tar:
        for member in tar:
            inside = member.name.split("/", 1)[-1]
            if member.isfile() and (inside == "rustify-server" or inside.startswith("web/")):
                files.append((f"rustify_server/{inside}", tar.extractfile(member).read(), 0o755 if inside == "rustify-server" else 0o644))
    readme = (pip / "README.md").read_text(encoding="utf-8")
    files.append((f"{info}/METADATA", "\n".join([
        "Metadata-Version: 2.4", "Name: rustify-server", f"Version: {version}", "Summary: Rustify's server: your music player in a browser",
        "Author: Pablo Soage", "License-Expression: GPL-3.0-only", "Requires-Python: >=3.8", f"Project-URL: Homepage, {REPO}",
        f"Project-URL: Issues, {REPO}/issues", "Classifier: Operating System :: POSIX :: Linux", "Classifier: Programming Language :: Rust",
        "Classifier: Topic :: Multimedia :: Sound/Audio :: Players", "Description-Content-Type: text/markdown", "", readme]).encode(), 0o644))
    tags = [f"Tag: py3-none-{p}" for p in platform.split("-", 2)[2].split(".")]
    files.append((f"{info}/WHEEL", "\n".join(["Wheel-Version: 1.0", "Generator: rustify", "Root-Is-Purelib: false", *tags, ""]).encode(), 0o644))
    files.append((f"{info}/entry_points.txt", b"[console_scripts]\nrustify-server = rustify_server:main\n", 0o644))
    record = f"{info}/RECORD"
    listed = "".join(f"{n},sha256={base64.urlsafe_b64encode(hashlib.sha256(d).digest()).decode().rstrip('=')},{len(d)}\n" for n, d, _ in files)
    files.append((record, (listed + f"{record},,\n").encode(), 0o644))
    with zipfile.ZipFile(folder / f"rustify_server-{version}-{platform}.whl", "w", zipfile.ZIP_DEFLATED) as out:
        for name, data, mode in files:
            entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            entry.external_attr = (0o100000 | mode) << 16
            entry.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(entry, data)


if __name__ == "__main__":
    main()

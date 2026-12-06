#!/usr/bin/env python3
"""Build the PS1 game logo index the Android app bundles (assets/ps1-logos.tsv).

Source: RetroArch's libretro-thumbnails set for the PlayStation, whose Named_Logos folder holds a
transparent logo ("marquee") for thousands of games, named by Redump dump name:
    https://github.com/libretro-thumbnails/Sony_-_PlayStation
The app downloads the images from raw.githubusercontent.com, which serves a symlinked file as the
text of its target rather than the image, so every name here is resolved to a real image file.

Each line is one game, by match key, with the real logo files for it, most widely useful first
(USA, then World, then Europe, then the rest; second and later discs only when there is nothing
else):

    <match key>\t<file>|<file>|<file>

The match key is the same as the fan art index's: the title with region/disc tags, a trailing
", The" style article and every non-alphanumeric character removed, lower-cased.
Ps1GameMedia.fanArtKey() in the app must stay identical to logo_key() below.

The repository is large (tens of thousands of images); a clone without them is enough, since only
the tree and the symlinks (a few bytes each) are read:
    git clone --bare --filter=blob:limit=1k https://github.com/libretro-thumbnails/Sony_-_PlayStation.git ps1-thumbs.git

Usage (run with -I so nothing next to the downloaded data is imported):
    python -I tools/logos/build_ps1_logo_index.py ps1-thumbs.git android/app/src/main/assets/ps1-logos.tsv
"""
import posixpath
import re
import subprocess
import sys

FOLDER = "Named_Logos"
MAX_PER_GAME = 4
REGION_ORDER = ("USA", "World", "Europe")


def logo_key(title: str) -> str:
    t = re.sub(r"\s*[\(\[][^)\]]*[\)\]]", "", title).strip().lower()
    m = re.match(r"^(.*?),\s*(the|a|an)(\s*-\s*.*|\s*:\s*.*)?$", t)
    if m:
        t = f"{m.group(2)} {m.group(1)}{m.group(3) or ''}"
    t = t.replace("&", " and ")
    return re.sub(r"[^a-z0-9]", "", t)


def git(repo: str, *args: str, stdin: bytes | None = None) -> bytes:
    return subprocess.run(["git", "--git-dir", repo, *args], input=stdin, capture_output=True, check=True).stdout


def rank(name: str) -> tuple:
    region = re.search(r"\(([^)]*)\)", name)
    tags = region.group(1).split(", ") if region else []
    region_rank = min((REGION_ORDER.index(t) for t in tags if t in REGION_ORDER), default=len(REGION_ORDER))
    later_disc = bool(re.search(r"\(Disc [2-9]\)", name))
    # Plain releases before revisions, alternates and re-releases.
    extras = len(re.findall(r"\((Rev [^)]*|Alt[^)]*|EDC|Beta[^)]*|Demo|Proto[^)]*)\)", name))
    return (later_disc, region_rank, extras, len(name), name)


def main(repo: str, out_path: str) -> None:
    entries = []  # (mode, sha, file name)
    for line in git(repo, "ls-tree", "-z", "master", f"{FOLDER}/").split(b"\0"):
        if not line:
            continue
        meta, path = line.split(b"\t", 1)
        mode, _kind, sha = meta.decode().split()
        entries.append((mode, sha, posixpath.basename(path.decode("utf-8"))))
    real = {name for mode, _, name in entries if mode != "120000"}
    links = [(sha, name) for mode, sha, name in entries if mode == "120000"]

    # Resolve each symlink to the real file it names (all in the same folder).
    out = git(repo, "cat-file", "--batch", stdin="".join(f"{sha}\n" for sha, _ in links).encode())
    target_of = {}
    pos = 0
    for _sha, name in links:
        header_end = out.index(b"\n", pos)
        size = int(out[pos:header_end].split()[2])
        target = out[header_end + 1:header_end + 1 + size].decode("utf-8").strip()
        pos = header_end + 1 + size + 1
        target = posixpath.normpath(posixpath.join(FOLDER, target))
        if posixpath.dirname(target) == FOLDER and posixpath.basename(target) in real:
            target_of[name] = posixpath.basename(target)

    by_key: dict[str, set[str]] = {}
    for _mode, _sha, name in entries:
        file = name if name in real else target_of.get(name)
        if not file or not name.endswith(".png"):
            continue
        key = logo_key(name[:-4])
        if key:
            by_key.setdefault(key, set()).add(file)

    lines = []
    for key in sorted(by_key):
        files = sorted(by_key[key], key=lambda f: rank(f[:-4]))
        if any(not rank(f[:-4])[0] for f in files):
            files = [f for f in files if not rank(f[:-4])[0]]
        lines.append(f"{key}\t{'|'.join(f[:-4] for f in files[:MAX_PER_GAME])}")

    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("# PS1 game logo index: match key, then libretro-thumbnails Named_Logos file names (no .png).\n")
        f.write("# Source: github.com/libretro-thumbnails/Sony_-_PlayStation. See ps1-logos-NOTICE.txt.\n")
        f.write("# Rebuild with tools/logos/build_ps1_logo_index.py.\n")
        f.write("\n".join(lines) + "\n")
    print(f"{len(lines)} games, {len(real)} logo images, {len(target_of)} of {len(links)} symlinks resolved")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])

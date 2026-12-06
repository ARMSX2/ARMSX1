#!/usr/bin/env python3
"""Build a PS1 LaunchBox image index the Android app bundles: the game logos (assets/ps1-logos.tsv,
LaunchBox's "Clear Logo" images) or the disc pictures (assets/ps1-discs.tsv, its "Disc" images).

Source: the LaunchBox Games Database, free to use without an account or key. Its metadata is
downloadable as one file:
    https://gamesdb.launchbox-app.com/Metadata.zip
and its images are served from https://images.launchbox-app.com/<FileName>.

Each line is one name a game is known by (its main name and each alternate name), with that
game's images of the chosen type:

    <match key>\t<file>:<region>|<file>:<region>

Regions are LaunchBox's names (empty when it gives none), most widely useful first (North America,
World, unspecified, Europe, ..., Japan); the app picks the one for the game's own region.

The match key is the same as the fan art index's: the title with region/disc tags, a trailing
", The" style article and every non-alphanumeric character removed, lower-cased.
Ps1GameMedia.fanArtKey() in the app must stay identical to logo_key() below.

Usage (run with -I so nothing next to the downloaded data is imported):
    python -I tools/logos/build_ps1_logo_index.py Metadata.zip android/app/src/main/assets/ps1-logos.tsv
    python -I tools/logos/build_ps1_logo_index.py Metadata.zip android/app/src/main/assets/ps1-discs.tsv Disc
"""
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

PLATFORM = "Sony Playstation"
DEFAULT_TYPE = "Clear Logo"
NOTICE = {"Clear Logo": "ps1-logos-NOTICE.txt", "Disc": "ps1-discs-NOTICE.txt"}
MAX_PER_GAME = 6
REGION_ORDER = ("North America", "United States", "World", "", "Europe", "United Kingdom")


def logo_key(title: str) -> str:
    t = re.sub(r"\s*[\(\[][^)\]]*[\)\]]", "", title).strip().lower()
    # Redump writes "Legend of Dragoon, The" and "Grand Theft Auto, The - London"; put the article
    # back in front so both spellings meet.
    m = re.match(r"^(.*?),\s*(the|a|an)(\s*-\s*.*|\s*:\s*.*)?$", t)
    if m:
        t = f"{m.group(2)} {m.group(1)}{m.group(3) or ''}"
    t = t.replace("&", " and ")
    return re.sub(r"[^a-z0-9]", "", t)


def rank(entry: tuple[str, str]) -> tuple:
    region = entry[1]
    if region in REGION_ORDER:
        return (0, REGION_ORDER.index(region))
    return (2 if region == "Japan" else 1, 0)


def main(zip_path: str, out_path: str, image_type: str = DEFAULT_TYPE) -> None:
    names: dict[str, list[str]] = {}               # DatabaseID -> main names
    alternates: dict[str, list[str]] = {}
    logos: dict[str, list[tuple[str, str]]] = {}   # DatabaseID -> (file, region)
    with zipfile.ZipFile(zip_path) as z, z.open("Metadata.xml") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            tag = el.tag
            if tag == "Game":
                if el.findtext("Platform") == PLATFORM:
                    names.setdefault(el.findtext("DatabaseID") or "", []).append(el.findtext("Name") or "")
                el.clear()
            elif tag == "GameAlternateName":
                alt = el.findtext("AlternateName")
                if alt:
                    alternates.setdefault(el.findtext("DatabaseID") or "", []).append(alt)
                el.clear()
            elif tag == "GameImage":
                if el.findtext("Type") == image_type:
                    file = el.findtext("FileName") or ""
                    region = (el.findtext("Region") or "").strip()
                    if re.fullmatch(r"[0-9A-Za-z._-]+\.(png|jpg|jpeg)", file) and not re.search(r"[:|\t\n]", region):
                        logos.setdefault(el.findtext("DatabaseID") or "", []).append((file, region))
                el.clear()

    index: dict[str, list[str]] = {}
    games_with_logos = 0
    for gid, main_names in names.items():
        files = sorted(logos.get(gid, []), key=rank)[:MAX_PER_GAME]
        if not files:
            continue
        games_with_logos += 1
        entries = [f"{file}:{region}" for file, region in files]
        for name in main_names + alternates.get(gid, []):
            key = logo_key(name)
            # First game to claim a key keeps it, so a main name is never overwritten by another
            # game's alternate name.
            if key and key not in index:
                index[key] = entries

    with open(out_path, "w", encoding="utf-8", newline="\n") as out:
        out.write(f"# PS1 LaunchBox '{image_type}' image index: match key, then file:region entries.\n")
        notice = NOTICE.get(image_type, "the matching NOTICE file")
        out.write(f"# Source: LaunchBox Games Database (gamesdb.launchbox-app.com). See {notice}.\n")
        out.write("# Rebuild with tools/logos/build_ps1_logo_index.py.\n")
        for key in sorted(index):
            out.write(f"{key}\t{'|'.join(index[key])}\n")
    print(f"{len(names)} PS1 games, {games_with_logos} with '{image_type}' images, {len(index)} match keys")


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    main(*sys.argv[1:])

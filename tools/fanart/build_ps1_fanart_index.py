#!/usr/bin/env python3
"""Build the PS1 fan art index the Android app bundles (assets/ps1-fanart.tsv).

Source: the LaunchBox Games Database, which is downloadable without an account or API key:
    https://gamesdb.launchbox-app.com/Metadata.zip
Its images are served, also without a key, from https://images.launchbox-app.com/<FileName>.

For every "Sony Playstation" game that has "Fanart - Background" images, this writes one line per
name the game is known by (its main name and each alternate name):

    <match key>\t<file>|<file>|<file>

The match key is the title with region/disc tags, a trailing ", The" style article and every
non-alphanumeric character removed, lower-cased. Ps1GameMedia.fanArtKey() in the app must stay
identical to fan_art_key() below.

Usage (run with -I so nothing next to the downloaded data is imported):
    python -I tools/fanart/build_ps1_fanart_index.py Metadata.zip android/app/src/main/assets/ps1-fanart.tsv
"""
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

PLATFORM = "Sony Playstation"
FAN_ART = "Fanart - Background"
MAX_PER_GAME = 3
ARTICLES = ("the", "a", "an")


def fan_art_key(title: str) -> str:
    t = re.sub(r"\s*[\(\[][^)\]]*[\)\]]", "", title).strip().lower()
    # Redump writes "Legend of Dragoon, The" and "Grand Theft Auto, The - London"; put the article
    # back in front so both spellings meet.
    m = re.match(r"^(.*?),\s*(the|a|an)(\s*-\s*.*|\s*:\s*.*)?$", t)
    if m:
        t = f"{m.group(2)} {m.group(1)}{m.group(3) or ''}"
    t = t.replace("&", " and ")
    return re.sub(r"[^a-z0-9]", "", t)


def main(zip_path: str, out_path: str) -> None:
    names: dict[str, list[str]] = {}   # DatabaseID -> names
    art: dict[str, list[str]] = {}     # DatabaseID -> fan art files
    with zipfile.ZipFile(zip_path) as z, z.open("Metadata.xml") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            tag = el.tag
            if tag == "Game":
                if el.findtext("Platform") == PLATFORM:
                    names.setdefault(el.findtext("DatabaseID") or "", []).append(el.findtext("Name") or "")
                el.clear()
            elif tag == "GameAlternateName":
                gid = el.findtext("DatabaseID") or ""
                alt = el.findtext("AlternateName")
                if alt:
                    names.setdefault("alt:" + gid, []).append(alt)
                el.clear()
            elif tag == "GameImage":
                if el.findtext("Type") == FAN_ART:
                    file = el.findtext("FileName") or ""
                    if re.fullmatch(r"[0-9A-Za-z._-]+\.(jpg|jpeg|png)", file):
                        art.setdefault(el.findtext("DatabaseID") or "", []).append(file)
                el.clear()

    index: dict[str, list[str]] = {}
    games_with_art = 0
    for gid, main_names in names.items():
        if gid.startswith("alt:"):
            continue
        files = art.get(gid, [])[:MAX_PER_GAME]
        if not files:
            continue
        games_with_art += 1
        for name in main_names + names.get("alt:" + gid, []):
            key = fan_art_key(name)
            # First game to claim a key keeps it, so a main name is never overwritten by another
            # game's alternate name.
            if key and key not in index:
                index[key] = files

    ps1_games = sum(1 for gid in names if not gid.startswith("alt:"))
    with open(out_path, "w", encoding="utf-8", newline="\n") as out:
        out.write("# PS1 fan art index: match key, then LaunchBox image file names.\n")
        out.write("# Source: LaunchBox Games Database (gamesdb.launchbox-app.com). See ps1-fanart-NOTICE.txt.\n")
        out.write("# Rebuild with tools/fanart/build_ps1_fanart_index.py.\n")
        for key in sorted(index):
            out.write(f"{key}\t{'|'.join(index[key])}\n")
    print(f"{ps1_games} PS1 games, {games_with_art} with fan art, {len(index)} match keys", file=sys.stderr)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])

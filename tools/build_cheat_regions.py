#!/usr/bin/env python3
"""Work out which discs each bundled cheat list really fits: tools/cheat-regions.tsv.

A PS1 cheat is a raw memory address, and a game's regions rarely share addresses. Upstream titles
such as "(USA, Europe)" or "(World)" only say where the game was sold. A list used on the wrong disc
overwrites unrelated game data every frame, which shows up as slowdown, glitches and crashes.

The reference is a checkout of https://github.com/duckstation/chtdb, whose files are per serial. It
is used only to compare addresses; none of its codes, names or text are copied (they carry no licence).
Usage: python tools/build_cheat_regions.py <chtdb checkout> <pinned Libretro checkout>
"""
import argparse
from pathlib import Path
import re
import update_ps1_cheats as database

OUTPUT = database.ROOT / 'tools/cheat-regions.tsv'
WRITE = re.compile(r'^(?:80|30)([0-9A-F]{6})\s+[0-9A-F?]{4,8}', re.I)


def addresses(text):
    return {int(match[1], 16) & ~1 for match in map(WRITE.match, map(str.strip, text.splitlines())) if match}


def classify(codes, related, reference):
    """(verified, doubtful, excluded) serials, or None when the reference says nothing."""
    hits = {serial: len(codes & reference[serial]) for serial in related if serial in reference}
    best = max(hits.values(), default=0)
    # One shared address is enough when no other region's reference has any.
    single_region = len({database.serial_region(serial) for serial, count in hits.items() if count}) == 1
    verified = {serial for serial, count in hits.items()
                if best and count >= .5 * best and (count >= 2 or count >= .5 * len(codes) or single_region)}
    if not verified:
        return None
    regions = {database.serial_region(serial) for serial in verified}
    # A whole region is ruled out only by its own reference lists, none of which share the addresses.
    ruled_out = {region for region in map(database.serial_region, hits) if region not in regions and best >= 2
                 and all(count <= .1 * best for serial, count in hits.items() if database.serial_region(serial) == region)}
    excluded = {serial for serial in related if database.serial_region(serial) in ruled_out}
    spans = len({database.serial_region(serial) for serial in related}) > 1
    doubtful = {serial for serial in related - verified - excluded
                if spans or (serial in hits and best >= 2 and hits[serial] <= .1 * best)}
    return verified, doubtful, excluded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reference', type=Path)
    parser.add_argument('source', type=Path)
    args = parser.parse_args()
    reference = {}
    for file in (args.reference / 'cheats').glob('*.cht'):
        match = re.match(r'[A-Z]{4}-\d{5}', file.name)
        if match:
            reference.setdefault(match[0], set()).update(addresses(file.read_text(encoding='utf-8', errors='replace')))
    by_title, serial_revisions = database.load_metadata()
    rows = []
    for file in database.catalogue_paths(args.source):
        body, count, _ = database.convert(file.read_text(encoding='utf-8-sig'), file.stem)
        if not count:
            continue
        _, related = database.match_metadata(file.stem, by_title, serial_revisions)
        found = classify(addresses(body), related, reference)
        if found:
            rows.append('\t'.join([file.stem] + [','.join(sorted(part)) for part in found]))
    OUTPUT.write_text('# list\tverified serials\tdoubtful serials (ask first)\texcluded serials (other region\'s addresses)\n'
                      + '\n'.join(rows) + '\n', encoding='utf-8', newline='\n')
    print(f'{len(rows)} lists classified.')


if __name__ == '__main__':
    main()

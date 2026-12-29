#!/bin/sh
# Screenshots of Big Picture in a booted simulator with the app installed.
# Usage: sh big-picture-shots.sh <device> <output folder>
set -u
device="$1"; out="$2"; app=com.armsx.armsx1
mkdir -p "$out"
games="$(find "$(xcrun simctl get_app_container "$device" $app data)" -type d -name Games | head -1)"
[ -n "$games" ] || exit 1
while IFS='|' read -r name serial; do
  head -c 4096 /dev/zero > "$games/$name.chd"
  # curl writes nothing when the download fails, so there is no broken picture to clear away.
  curl -sfL -m 20 "https://raw.githubusercontent.com/xlenore/psx-covers/main/covers/default/$serial.jpg" -o "$games/$name.jpg" || echo "no cover for $name"
done <<'LIST'
Ape Escape (USA)|SCUS-94423
Castlevania - Symphony of the Night (USA)|SLUS-00067
Crash Bandicoot (USA)|SCUS-94900
Final Fantasy VII (USA)|SCUS-94163
Gran Turismo 2 (USA)|SCUS-94455
Metal Gear Solid (USA)|SLUS-00594
Resident Evil 2 (USA)|SLUS-00421
Silent Hill (USA)|SLUS-00707
Spyro the Dragon (USA)|SCUS-94228
Tekken 3 (USA)|SCUS-94402
Tomb Raider (USA)|SLUS-00152
LIST
shot() { # name, seconds, launch arguments
  name="$1"; seconds="$2"; shift 2
  xcrun simctl terminate "$device" $app 2>/dev/null
  xcrun simctl launch "$device" $app -ui.bigPicture.startIn YES -ui.bigPicture.holidayLooks NO "$@" >/dev/null
  sleep "$seconds"
  xcrun simctl io "$device" screenshot "$out/$name.png" >/dev/null 2>&1
}
shot carousel 10 -pressButtons "right right right"
shot wheel 7 -ui.bigPicture.view wheel
shot wheel-left 7 -ui.bigPicture.view wheelLeft -pressButtons "r1 r1 r1"
shot row 7 -ui.bigPicture.view row -pressButtons "l1 r2"
shot discs 8 -ui.bigPicture.covers disc
shot settings 6 -pressButtons "menu"
shot settings-move 7 -pressButtons "menu left left y right"
shot themes 9 -pressButtons "menu right a down down down down a down down"
shot customisation 8 -pressButtons "menu a down a down down"
shot game 8 -pressButtons "y"
shot game-display 8 -pressButtons "y right a right"
shot game-closed 9 -pressButtons "y b"

# Attributed regional supplements

The Warped supplement is a derivative of the existing Libretro catalogue at commit
`12c21cf79f1e20eff6ac68b80875816c717d0a7a` and remains CC BY-SA 4.0, separately
from the app. See `android/app/src/main/assets/ps1-cheats-LICENSE.txt` for the
complete licence. Attribution: Libretro database contributors, Redump
contributors, and the original cheat authors named below.

## Crash Bandicoot - Warped (USA), SCUS-94244

Licensed input: [Libretro's existing Warped GameShark data](https://github.com/libretro/libretro-database/blob/12c21cf79f1e20eff6ac68b80875816c717d0a7a/cht/Sony%20-%20PlayStation/Crash%20Bandicoot%203%20-%20Warped%20%28Europe%29%20%28GameShark%29.cht).

That file's European label is not used as evidence of USA compatibility. Only
six groups whose exact addresses/values are independently listed for USA
`SCUS-94244` are included in the USA supplement:

- CodeBoy: 99 Lives, Enable All Powers, Have All Gems, Have All Sapphires and
  Have All Crystals. [Author's USA listings](https://gamehacking.org/game/88639?hacker=CodeBoy).
- SonicBlueTM: Have All Platinum Relics. [Author's USA listing](https://gamehacking.org/game/88639?hacker=SonicBlueTM).

Changes: selected those six groups, recorded their authors and regional
verification, and assigned a separate USA title/serial. Other groups in the
European input have not been copied into the USA list. No game, BIOS or save
data is included. This provenance check is not an in-game effect test, and no
claim is made for untested pressings, betas or revisions that reuse an ID.

## Silent Hill (USA), SLUS-00707

Licensed input: Libretro's `Silent Hill (World) (GameShark).cht` at the commit above. Its addresses are
those of the European disc (SLES-01514), so on the USA disc it overwrites unrelated data every frame.

Changes: selected Infinite Health and Infinite Ammo & No Reloads, and moved each address up by `0xA10`,
where the USA disc keeps the same variables. The two resulting addresses, `800BA0BE` and `800BA008`, are
the ones public USA listings give for health and ammo
([PSX Data Center](https://psxdatacenter.com/games/U/S/SLUS-00707.html),
[Almar's Guides](https://almarsguides.com/retro/walkthroughs/ps1/games/silenthill/gameshark/)).
The other groups are left out because no USA listing confirms them. Not tested in the game.

`tools/update_ps1_cheats.py` merges these files with the pinned upstream data
deterministically. Do not relabel another regional list without independent
evidence, or silently replace an identically named upstream catalogue.

The previously added Tony Hawk USA score/special-meter supplement was removed
from bundled inputs on 2026-10-14 at the user's request, pending clarification
of redistribution rights. This is a precaution, not a finding of infringement.
The upstream Tony Hawk USA/Japan catalogue is unchanged. No replacement is
claimed to be independently developed until memory research and effect tests
have actually established it.

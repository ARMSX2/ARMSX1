# iOS frontend integration

Register ArmSX1 as a URL-based emulator. Import the game and BIOS into ArmSX1 first.
Launch using `armsx1://launch?game=Crash%20Bandicoot.chd`. The game parameter is
the exact imported filename, including extension, encoded as a URL query value.
CHD, CUE, ISO, PBP and M3U library entries use the same mechanism. Arbitrary external
filesystem paths are not accepted. Duplicate filenames are rejected.

An optional percent-encoded return parameter can specify a frontend's custom URL
scheme, for example `&return=myfrontend%3A%2F%2F`. On normal dismissal of the
game view ArmSX1 asks iOS to open that URL. The frontend must register its own
scheme; iOS may decline the request. A launch while a game is already open is ignored.

Long-press a game in ArmSX1 and choose Copy frontend launch URL to obtain its link. The Apple TV build
accepts the same URLs; tvOS has no clipboard, so build the link from the filename.

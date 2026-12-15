package com.armsx2.core

import org.junit.Assert.assertEquals
import org.junit.Test

class Ps1PlaylistVisibilityTest {
    private fun entry(id: String) = Ps1PlaylistVisibility.Entry(
        id, Ps1SafText.documentLocation(id)!!, id.substringAfterLast('/'), ignoreReferenceCase = true,
    )

    /** Game.m3u in the games folder, its discs in psx-data beside it, each folder picked on its own. */
    @Test
    fun aPlaylistHidesDiscsKeptInAFolderBesideIt() {
        val playlist = entry("primary:ROMs/psx/Final Fantasy VII.m3u")
        val single = entry("primary:ROMs/psx/Crash Bandicoot.chd")
        val discs = (1..3).map { entry("primary:ROMs/psx-data/Final Fantasy VII (Disc $it).chd") }
        val text = discs.joinToString("\n") { "../PSX-Data/" + it.name }
        val hidden = Ps1PlaylistVisibility.hiddenIds(listOf(playlist, single) + discs) {
            if (it == playlist) text else null
        }
        assertEquals(discs.map { it.id }.toSet(), hidden)
    }

    @Test
    fun aPlaylistHidesDiscsInAFolderBelowIt() {
        val playlist = entry("primary:psx/Metal Gear Solid.m3u")
        val discs = (1..2).map { entry("primary:psx/psx-data/Metal Gear Solid (Disc $it).chd") }
        val hidden = Ps1PlaylistVisibility.hiddenIds(listOf(playlist) + discs) {
            if (it == playlist) discs.joinToString("\n") { "psx-data/" + it.name } else null
        }
        assertEquals(discs.map { it.id }.toSet(), hidden)
    }

    @Test
    fun aPlaylistWhoseDiscsAreMissingHidesNothing() {
        val playlist = entry("primary:ROMs/psx/Game.m3u")
        val other = entry("primary:ROMs/psx-data/Other Game (Disc 1).chd")
        val hidden = Ps1PlaylistVisibility.hiddenIds(listOf(playlist, other)) {
            if (it == playlist) "../psx-data/Game (Disc 1).chd" else null
        }
        assertEquals(emptySet<String>(), hidden)
    }
}

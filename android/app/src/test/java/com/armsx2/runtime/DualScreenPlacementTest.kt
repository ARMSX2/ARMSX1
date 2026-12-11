package com.armsx2.runtime

import com.armsx2.runtime.DualScreen.Mode
import com.armsx2.runtime.DualScreen.Placement
import org.junit.Assert.assertEquals
import org.junit.Test

class DualScreenPlacementTest {
    private fun place(
        mode: Mode,
        second: Boolean = true,
        inGame: Boolean = true,
        edit: Boolean = false,
        companion: Boolean = false,
    ) = DualScreen.placement(mode, second, inGame, edit, companion)

    @Test fun aBuiltInSecondScreenStartsOnTheDashboard() {
        assertEquals(Mode.GAME_MAIN_DASH, DualScreen.defaultMode(secondIsBuiltIn = true))
        assertEquals(Mode.OFF, DualScreen.defaultMode(secondIsBuiltIn = false))
    }

    @Test fun onlyTheDevicesOwnScreenCountsAsBuiltIn() {
        fun display(type: String) =
            "Display id 4: DisplayInfo{\"Screen-2\", displayId 4, rotation 0, state ON, type $type, uniqueId \"local:1\"}, isValid=true"
        assertEquals(true, DualScreen.isBuiltIn(display("INTERNAL")))
        assertEquals(true, DualScreen.isBuiltIn(display("BUILT_IN")))
        listOf("EXTERNAL", "HDMI", "WIFI", "OVERLAY", "VIRTUAL").forEach {
            assertEquals(false, DualScreen.isBuiltIn(display(it)))
        }
    }

    @Test fun offNeverUsesTheSecondScreen() {
        assertEquals(Placement.NONE, place(Mode.OFF))
        assertEquals(Placement.NONE, place(Mode.OFF, edit = true))
    }

    @Test fun singleDisplayIsUnchangedInEveryMode() {
        Mode.entries.forEach { assertEquals(Placement.NONE, place(it, second = false)) }
    }

    @Test fun gameOnMainPutsControlsOnTheOtherScreen() {
        assertEquals(Placement.CONTROLS_ON_SECOND, place(Mode.GAME_MAIN))
        assertEquals(Placement.CONTROLS_ON_SECOND, place(Mode.GAME_MAIN, inGame = false, edit = true))
        assertEquals(Placement.NONE, place(Mode.GAME_MAIN, inGame = false))
    }

    @Test fun gameOnSecondMovesOnlyARunningGame() {
        assertEquals(Placement.GAME_ON_SECOND, place(Mode.GAME_SECOND))
        assertEquals(Placement.NONE, place(Mode.GAME_SECOND, inGame = false, edit = true))
    }

    @Test fun fanArtModeShowsArtOnlyDuringAGame() {
        assertEquals(Placement.ART_ON_SECOND, place(Mode.GAME_MAIN_ART))
        assertEquals(Placement.NONE, place(Mode.GAME_MAIN_ART, inGame = false, edit = true))
        assertEquals(Placement.NONE, place(Mode.GAME_MAIN_ART, inGame = false))
    }

    @Test fun dashboardModeShowsTheDashboardOnlyDuringAGame() {
        assertEquals(Placement.DASH_ON_SECOND, place(Mode.GAME_MAIN_DASH))
        assertEquals(Placement.NONE, place(Mode.GAME_MAIN_DASH, inGame = false, edit = true))
        assertEquals(Placement.NONE, place(Mode.GAME_MAIN_DASH, inGame = false))
    }

    @Test fun ctrCompanionKeepsTheSecondScreen() {
        Mode.entries.forEach { assertEquals(Placement.NONE, place(it, companion = true)) }
    }

    @Test fun libraryArtOnlyOutOfAGame() {
        Mode.entries.filter { it != Mode.OFF }.forEach { mode ->
            assertEquals(Placement.LIBRARY_ON_SECOND,
                DualScreen.placement(mode, true, inGame = false, touchEditMode = false, companionShowing = false, libraryArt = true))
            assertEquals(Placement.NONE,
                DualScreen.placement(mode, true, inGame = false, touchEditMode = false, companionShowing = false, libraryArt = false))
        }
        assertEquals(Placement.NONE,
            DualScreen.placement(Mode.OFF, true, inGame = false, touchEditMode = false, companionShowing = false, libraryArt = true))
        assertEquals(Placement.CONTROLS_ON_SECOND,
            DualScreen.placement(Mode.GAME_MAIN, true, inGame = true, touchEditMode = false, companionShowing = false, libraryArt = true))
    }

    @Test fun settingsOnTheSecondScreenOnlyOutOfAGame() {
        Mode.entries.filter { it != Mode.OFF }.forEach { mode ->
            assertEquals(Placement.SETTINGS_ON_SECOND, DualScreen.placement(mode, true, inGame = false,
                touchEditMode = false, companionShowing = false, libraryArt = true, settingsOpen = true))
        }
        assertEquals(Placement.CONTROLS_ON_SECOND, DualScreen.placement(Mode.GAME_MAIN, true, inGame = true,
            touchEditMode = false, companionShowing = false, libraryArt = true, settingsOpen = true))
        assertEquals(Placement.NONE, DualScreen.placement(Mode.GAME_MAIN, false, inGame = false,
            touchEditMode = false, companionShowing = false, libraryArt = true, settingsOpen = true))
    }

    @Test fun settingsOnTheMainScreenPutsItsHelpOnTheSecond() {
        Mode.entries.filter { it != Mode.OFF }.forEach { mode ->
            // Even with the library art off: the help is what the second screen shows then.
            listOf(true, false).forEach { art ->
                assertEquals(Placement.HELP_ON_SECOND, DualScreen.placement(mode, true, inGame = false,
                    touchEditMode = false, companionShowing = false, libraryArt = art, settingsOnMain = true))
            }
        }
        // Settings moved to the second screen itself wins, and a game or the touch editor keeps its own.
        assertEquals(Placement.SETTINGS_ON_SECOND, DualScreen.placement(Mode.GAME_MAIN, true, inGame = false,
            touchEditMode = false, companionShowing = false, settingsOpen = true, settingsOnMain = true))
        assertEquals(Placement.CONTROLS_ON_SECOND, DualScreen.placement(Mode.GAME_MAIN, true, inGame = true,
            touchEditMode = false, companionShowing = false, settingsOnMain = true))
        assertEquals(Placement.CONTROLS_ON_SECOND, DualScreen.placement(Mode.GAME_MAIN, true, inGame = false,
            touchEditMode = true, companionShowing = false, settingsOnMain = true))
        assertEquals(Placement.NONE, DualScreen.placement(Mode.OFF, true, inGame = false,
            touchEditMode = false, companionShowing = false, settingsOnMain = true))
    }

    @Test fun unknownStoredModeFallsBackToOff() {
        assertEquals(Mode.OFF, Mode.fromKey(null))
        assertEquals(Mode.OFF, Mode.fromKey("bogus"))
        assertEquals(Mode.GAME_SECOND, Mode.fromKey("game_second"))
    }
}

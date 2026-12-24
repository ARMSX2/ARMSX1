package com.armsx2.ui.touch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchLayoutIdentityTest {
    @Test fun corePlaceholderIsNotASerial() {
        assertNull(TouchLayoutIdentity.coreSerial(""))
        assertNull(TouchLayoutIdentity.coreSerial("00000000"))
        assertNull(TouchLayoutIdentity.coreSerial(null))
        assertEquals("SLUS-01234", TouchLayoutIdentity.coreSerial(" SLUS-01234 "))
    }

    @Test fun candidatesDropBlanksAndRepeats() {
        assertEquals(listOf("SLUS-01234", "Threads of Fate"),
            TouchLayoutIdentity.candidates("SLUS-01234", null, " ", "Threads of Fate", "SLUS-01234"))
    }

    // The relaunch bug: the profile was bound under the disc serial, but at boot (before the core
    // has read the disc) the game resolves to its filename. The save now lands under both, so
    // the boot-time lookup finds it straight away.
    @Test fun bootTimeLookupFindsAProfileSavedUnderBothKeys() {
        val saved = TouchLayoutIdentity.candidates("SLUS-01234", "Threads of Fate").toSet()
        val atBoot = TouchLayoutIdentity.candidates("Threads of Fate", "Threads of Fate", null)
        assertEquals("Threads of Fate", TouchLayoutIdentity.pick(atBoot) { it in saved })
    }

    // Saves made before the fix exist only under the serial; once the serial is known the
    // lookup goes there, even though the filename key comes first in the list.
    @Test fun olderSaveUnderTheSerialIsFoundOnceTheSerialIsKnown() {
        val saved = setOf("SLUS-01234")
        val later = TouchLayoutIdentity.candidates("SLUS-01234", "Threads of Fate", "SLUS-01234")
        assertEquals("SLUS-01234", TouchLayoutIdentity.pick(later) { it in saved })
        val laterFilenameFirst = TouchLayoutIdentity.candidates("Threads of Fate", "SLUS-01234")
        assertEquals("SLUS-01234", TouchLayoutIdentity.pick(laterFilenameFirst) { it in saved })
    }

    @Test fun nothingSavedPicksThePrimaryKey() {
        assertEquals("SLUS-01234",
            TouchLayoutIdentity.pick(listOf("SLUS-01234", "Threads of Fate")) { false })
        assertNull(TouchLayoutIdentity.pick(emptyList()) { true })
    }
}

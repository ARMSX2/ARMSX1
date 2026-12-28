package com.armsx2.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemBarInsetsTest {
    @Test fun barsOnlyLoseTheirSpaceWhereTheAppReallyHidesThem() {
        assertTrue("library, full screen", systemBarsStayHidden(showSystemBars = false, multiWindow = false))
        assertFalse("library, split screen", systemBarsStayHidden(showSystemBars = false, multiWindow = true))
        assertFalse("setup wizard", systemBarsStayHidden(showSystemBars = true, multiWindow = false))
    }
}

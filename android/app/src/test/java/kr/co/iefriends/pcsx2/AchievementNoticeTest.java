// SPDX-License-Identifier: GPL-3.0-or-later
package kr.co.iefriends.pcsx2;

import static org.junit.Assert.*;
import com.armsx2.ui.RaToasts;
import org.junit.Test;

public class AchievementNoticeTest {
    @Test public void eachSwitchHidesItsOwnPopUps() {
        for (int kind : new int[]{RaToasts.KIND_INFO, RaToasts.KIND_LOGIN, RaToasts.KIND_GAME, RaToasts.KIND_UNLOCK}) {
            assertTrue(SwanAchievementsTransport.wanted(kind, true, true, false));
            assertFalse(SwanAchievementsTransport.wanted(kind, true, false, true));
        }
        assertTrue(SwanAchievementsTransport.wanted(RaToasts.KIND_LEADERBOARD, true, false, true));
        assertFalse(SwanAchievementsTransport.wanted(RaToasts.KIND_LEADERBOARD, true, true, false));
    }
    @Test public void errorsShowUnlessAchievementsAreOff() {
        assertTrue(SwanAchievementsTransport.wanted(RaToasts.KIND_ERROR, true, false, false));
        assertFalse(SwanAchievementsTransport.wanted(RaToasts.KIND_ERROR, false, true, true));
    }
}

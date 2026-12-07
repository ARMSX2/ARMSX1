package com.armsx2.ui

import android.content.Context
import android.os.BatteryManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.EmuState
import com.armsx2.EnglishTitles
import com.armsx2.PlayTime
import com.armsx2.i18n.str
import com.armsx2.runtime.MainActivityRuntime
import kotlinx.coroutines.delay

/**
 * The second screen as a dashboard for the running game: the time and battery along the top, the
 * game's box art, name, frame rate, play time and achievement progress, and big touch buttons for
 * the things worth reaching without the pause menu (save, load, fast-forward, pause, screenshot).
 * The game and its controls stay on the main screen. Drawn over the game's fan art, dimmed.
 */
@Composable
fun DualScreenDashboard() {
    val game = MainActivityRuntime.currentGame.value ?: return
    val state = MainActivityRuntime.eState.value
    val context = LocalContext.current
    val serial = game.serial?.takeIf { it.isNotBlank() }
        ?: runCatching { kr.co.iefriends.pcsx2.NativeApp.getGameSerial() }.getOrNull()?.takeIf { it.isNotBlank() }

    val clock by produceState("") {
        val format = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        while (true) { value = java.time.LocalTime.now().format(format); delay(5_000) }
    }
    val battery by produceState(-1) {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        while (true) {
            value = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            delay(30_000)
        }
    }
    val fps by produceState(0f) {
        while (true) {
            value = runCatching { kr.co.iefriends.pcsx2.NativeApp.getFPS() }.getOrDefault(0f)
            delay(500)
        }
    }
    val played by produceState(PlayTime.totalSecondsIncludingSession(serial), serial) {
        while (true) { value = PlayTime.totalSecondsIncludingSession(serial); delay(30_000) }
    }
    PlayTime.revision.value
    val achievements = PlayTime.achievements(serial)
    val accent = MaterialTheme.colorScheme.primary

    Box(Modifier.fillMaxSize().background(Color(0xB3000000))) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(clock, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (battery in 0..100) {
                    Text("$battery%", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
            // Box art beside the game's figures.
            Row(
                Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true)) {
                    androidx.compose.runtime.key(game.uri) {
                        com.armsx2.ui.common.GameCoverArt(game, Modifier.fillMaxSize())
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        game.displayTitle(EnglishTitles.enabled.value),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        if (fps > 0f) Figure("FPS", String.format(java.util.Locale.US, "%.1f", fps))
                        PlayTime.formatPlayed(played).takeIf { it.isNotEmpty() }?.let {
                            Figure(str("dualScreen.dash.played"), it)
                        }
                        achievements?.let {
                            Figure(str("dualScreen.dash.achievements"), "${it.softcore}/${it.total}")
                        }
                    }
                }
            }
            val runtime = MainActivityRuntime.instance
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashButton("▼", str("dualScreen.dash.save"), accent, Modifier.weight(1f)) { runtime?.saveState() }
                DashButton("▲", str("dualScreen.dash.load"), accent, Modifier.weight(1f)) { runtime?.loadState() }
                DashButton(
                    "▶▶", str("dualScreen.dash.fastForward"), accent, Modifier.weight(1f),
                    lit = GameOsd.fastForward.value,
                ) { runtime?.toggleFastForward() }
            }
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val paused = state == EmuState.PAUSED
                DashButton(
                    if (paused) "▶" else "❚❚",
                    str(if (paused) "dualScreen.dash.resume" else "dualScreen.dash.pause"),
                    accent, Modifier.weight(1f), lit = paused,
                ) { if (paused) MainActivityRuntime.resume() else MainActivityRuntime.pause() }
                DashButton("●", str("dualScreen.dash.screenshot"), accent, Modifier.weight(1f)) {
                    runtime?.let { com.armsx2.Screenshots.capture(it.applicationContext) }
                }
                DashButton("☰", str("dualScreen.dash.menu"), accent, Modifier.weight(1f)) { InGameOverlay.toggle() }
            }
        }
    }
}

@Composable
private fun Figure(label: String, value: String) {
    Column {
        Text(label.uppercase(), color = Color(0xB3FFFFFF), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Text(value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun DashButton(
    glyph: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    lit: Boolean = false,
    onTap: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(if (lit) accent.copy(alpha = 0.35f) else Color(0x26FFFFFF))
            .border(BorderStroke(2.dp, accent.copy(alpha = if (lit) 1f else 0.7f)), shape)
            .clickable(onClick = onTap)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(glyph, color = Color.White, fontSize = 18.sp, maxLines = 1)
        Text(
            label,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

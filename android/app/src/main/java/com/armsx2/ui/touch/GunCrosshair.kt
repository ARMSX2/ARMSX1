package com.armsx2.ui.touch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kr.co.iefriends.pcsx2.NativeApp

/** Marks where a GunCon points: it is aimed with the stick, and few games draw a sight of their own. */
@Composable
fun GunCrosshair() {
    var points by remember { mutableStateOf(FloatArray(0)) }
    LaunchedEffect(Unit) {
        while (true) {
            val next = NativeApp.gunPoints()
            if (!next.contentEquals(points)) points = next
            // Nothing to draw without a gun, so only look now and then for one being plugged in.
            if (next.isEmpty()) delay(500) else withFrameNanos { }
        }
    }
    val shown = points
    if (shown.isEmpty()) return
    Canvas(Modifier.fillMaxSize()) {
        for (i in 0 until shown.size / 3) {
            val centre = Offset(shown[i * 3 + 1] * size.width, shown[i * 3 + 2] * size.height)
            val colour = if (shown[i * 3] == 0f) Color(0xFFFF5252) else Color(0xFF40C4FF)
            for ((width, tint) in listOf(4.dp to Color.Black.copy(alpha = 0.6f), 2.dp to colour)) {
                drawCircle(tint, 12.dp.toPx(), centre, style = Stroke(width.toPx()))
                drawCircle(tint, width.toPx() * 0.7f, centre)
            }
        }
    }
}

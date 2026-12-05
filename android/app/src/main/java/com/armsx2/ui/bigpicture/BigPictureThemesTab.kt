package com.armsx2.ui.bigpicture

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.armsx2.i18n.str
import com.armsx2.ui.settings.controllerFocusable

/**
 * Settings > Themes: every Big Picture look as a card with a small preview in its own colours.
 * Choosing one switches the look at once (L and R still step through them in Big Picture), and
 * Settings opened from Big Picture recolours with it.
 */
@Composable
internal fun ThemesTab() {
    BigPicturePreferences.load()
    val chosen = BigPicturePreferences.look.intValue
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            str("themes.desc"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        // The looks in a drop-down, open to begin with.
        com.armsx2.ui.settings.CollapsibleSection(str("themes.looks"), initiallyExpanded = true) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = (maxWidth / 190.dp).toInt().coerceIn(2, 6)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigPictureLooks.all.withIndex().chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { (index, look) ->
                                key(look.key) {
                                    ThemeCard(look, index == chosen, Modifier.weight(1f)) {
                                        BigPicturePreferences.selectLook(index)
                                    }
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeCard(look: Look, chosen: Boolean, modifier: Modifier, onChoose: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val colors = MaterialTheme.colorScheme
    val id = "themes.look.${look.key}"
    // The fill follows the pad's highlight, so it moves with the outline; the look in use keeps its
    // tick and a coloured border. With nothing highlighted (touch), the look in use is filled.
    val nav = com.armsx2.ui.settings.SettingsControllerNav
    val lit = if (nav.hasSelection()) nav.isSelected(id) else chosen
    Column(
        modifier
            .controllerFocusable(id, shape, onConfirm = onChoose)
            .clip(shape)
            .background(if (lit) colors.primaryContainer else colors.surface, shape)
            .border(if (chosen) 3.dp else 1.dp, if (chosen) colors.primary else colors.outline.copy(alpha = 0.5f), shape)
            .clickable(onClick = onChoose)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The preview: the look's sky, a moulded panel in its colours, and its glow.
        Box(Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(10.dp))) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.verticalGradient(0f to look.skyTop, 0.55f to look.skyMid, 1f to look.skyLow))
                drawCircle(
                    Brush.radialGradient(listOf(look.glow.copy(alpha = 0.45f), Color.Transparent),
                        Offset(size.width / 2, size.height * 0.55f), size.width * 0.45f),
                    size.width * 0.45f, Offset(size.width / 2, size.height * 0.55f),
                )
                val pw = size.width * 0.34f
                val ph = size.height * 0.5f
                val left = (size.width - pw) / 2
                val top = (size.height - ph) / 2
                val r = CornerRadius(6.dp.toPx())
                drawRoundRect(look.panelEdge, Offset(left, top), Size(pw, ph), r)
                drawRoundRect(look.panelLight, Offset(left, top), Size(pw - 3.dp.toPx(), ph - 3.dp.toPx()), r)
                drawRoundRect(
                    Brush.linearGradient(listOf(look.panelFill, look.panelDark), Offset(left, top), Offset(left + pw, top + ph)),
                    Offset(left + 3.dp.toPx(), top + 3.dp.toPx()), Size(pw - 6.dp.toPx(), ph - 6.dp.toPx()), r,
                )
            }
            if (chosen) {
                Text(
                    "✓",
                    color = look.ink,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            str(look.nameKey),
            style = MaterialTheme.typography.titleSmall,
            color = if (lit) colors.onPrimaryContainer else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

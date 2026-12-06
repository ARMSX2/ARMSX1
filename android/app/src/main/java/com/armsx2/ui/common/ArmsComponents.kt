package com.armsx2.ui.common

import android.content.res.Configuration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.armsx2.R
import com.armsx2.ui.theme.ArmsBlue
import com.armsx2.ui.theme.ArmsCyan

@Composable
fun ArmsBackdrop(
    backgroundLayer: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    androidx.compose.runtime.LaunchedEffect(Unit) { com.armsx2.ui.home.LibraryBackground.ensureLoaded() }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val safeSides = if (isLandscape) {
        WindowInsetsSides.Bottom
    } else {
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.background,
        contentColor = colors.onBackground,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            // A full-bleed wallpaper layer (library video/image background) that
            // deliberately ignores the safe-area insets, so it reaches every screen
            // edge — including behind the gesture bar. Kept OUT of the inset-padded
            // content Box below; otherwise it stops short of the bottom edge and the
            // exposed strip reads as a bar (most visibly in landscape).
            if (backgroundLayer != null) {
                Box(modifier = Modifier.fillMaxSize(), content = backgroundLayer)
            } else if (com.armsx2.ui.theme.InterfacePreferences.psOne ||
                com.armsx2.ui.home.LibraryBackground.style.value == com.armsx2.ui.home.LibraryBackgroundStyle.PsOne) {
                PsOneBackdrop()
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(safeSides),
                    ),
                content = content,
            )
        }
    }
}

@Composable
fun ArmsLogo(modifier: Modifier = Modifier, showWordmark: Boolean = true, iconSize: Dp = 42.dp) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        // The ARMSX1 app icon, circle-cropped so its square corners don't show —
        // matches the round hero render. Loaded through Coil rather than
        // painterResource: ic_launcher is an <adaptive-icon> XML, which
        // painterResource cannot inflate (it only handles vectors and bitmaps).
        AsyncImage(
            model = R.mipmap.ic_launcher,
            contentDescription = "ARMSX1",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(iconSize).clip(CircleShape),
        )
        if (showWordmark) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = "ARMSX1",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.2.sp,
            )
        }
    }
}

@Composable
fun ArmsTopBar(
    title: String,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    horizontalPadding: Dp = 8.dp,
    // When true the bar hugs the BOTTOM of the screen (library toolbar setting): it
    // takes the navigation-bar inset instead of the status-bar inset, but keeps the
    // exact same rounded-pill shape so the top and bottom placements look identical.
    bottomEdge: Boolean = false,
    // No pill behind it: the title (and anything leading it, like a game's cover) sits straight on
    // the screen's background. Big Picture's game settings use it.
    bare: Boolean = false,
) {
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Also clear a top/centre display cutout (punch-hole camera). In portrait on a tall panel the
    // status bar can be hidden or shorter than the camera, so statusBars alone leaves the pill riding
    // up under the lens; take the larger of the two so the top bar always sits clear of it.
    // (#Isshin — S24 Ultra portrait.) Landscape/no-cutout devices see no change (cutout top is 0).
    val cutoutTop = WindowInsets.displayCutout.asPaddingValues().calculateTopPadding()
    val topInset = maxOf(statusBarPadding, cutoutTop)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = if (bottomEdge) 4.dp else topInset + 8.dp,
                bottom = if (bottomEdge) navBarPadding + 8.dp else 4.dp,
            ),
        shape = RoundedCornerShape(26.dp),
        color = if (bare) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surface,
        border = if (bare) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)),
        tonalElevation = 0.dp,
        shadowElevation = if (bare) 0.dp else 5.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().psOneBevel(com.armsx2.ui.theme.InterfacePreferences.psOne)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            if (leading != null) Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
    }
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val psOne = com.armsx2.ui.theme.InterfacePreferences.psOne
    val window = com.armsx2.ui.theme.InterfacePreferences.window.value
    val panelShape = RoundedCornerShape(if (psOne) 22.dp else 28.dp)
    val surface = MaterialTheme.colorScheme.surface
    val outline = MaterialTheme.colorScheme.outline
    val accent = MaterialTheme.colorScheme.primary
    // Settings > Customisation > Windows. Only the solid kinds cast a shadow: under a see-through
    // panel a shadow shows through as a dark smudge.
    val fill: Brush = when (window) {
        com.armsx2.ui.theme.WindowStyle.Solid, com.armsx2.ui.theme.WindowStyle.Glow -> SolidColor(surface)
        com.armsx2.ui.theme.WindowStyle.SeeThrough -> SolidColor(surface.copy(alpha = 0.55f))
        com.armsx2.ui.theme.WindowStyle.Glass -> Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.16f), surface.copy(alpha = 0.30f), Color.White.copy(alpha = 0.05f)),
        )
        com.armsx2.ui.theme.WindowStyle.Outline -> SolidColor(Color.Transparent)
    }
    val border = when (window) {
        com.armsx2.ui.theme.WindowStyle.Solid, com.armsx2.ui.theme.WindowStyle.SeeThrough ->
            BorderStroke(1.dp, outline.copy(alpha = 0.64f))
        com.armsx2.ui.theme.WindowStyle.Glass -> BorderStroke(
            1.5.dp,
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.12f))),
        )
        com.armsx2.ui.theme.WindowStyle.Outline -> BorderStroke(1.5.dp, outline.copy(alpha = 0.85f))
        com.armsx2.ui.theme.WindowStyle.Glow -> BorderStroke(2.dp, accent.copy(alpha = 0.9f))
    }
    val solid = window == com.armsx2.ui.theme.WindowStyle.Solid
    val glow = window == com.armsx2.ui.theme.WindowStyle.Glow
    Surface(
        modifier = modifier
            .then(
                if (glow) Modifier.shadow(18.dp, panelShape, ambientColor = accent, spotColor = accent)
                else Modifier,
            )
            .clip(panelShape),
        shape = panelShape,
        color = if (solid || glow) surface else Color.Transparent,
        border = border,
        tonalElevation = if (solid) 2.dp else 0.dp,
        shadowElevation = if (solid) 7.dp else 0.dp,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(fill)
                .psOneBevel(psOne)
                .padding(contentPadding),
        ) { content() }
    }
}

/**
 * A setting tile's fill in the chosen window style (Settings > Customisation > Windows), from its
 * [base] solid fill: halved for See-through, a faint frosted tint for Glass, none for Outline.
 */
@Composable
fun windowTileColor(base: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)): Color =
    when (com.armsx2.ui.theme.InterfacePreferences.window.value) {
        com.armsx2.ui.theme.WindowStyle.Solid, com.armsx2.ui.theme.WindowStyle.Glow -> base
        com.armsx2.ui.theme.WindowStyle.SeeThrough -> base.copy(alpha = base.alpha * 0.5f)
        com.armsx2.ui.theme.WindowStyle.Glass ->
            Color.White.copy(alpha = 0.08f).compositeOver(base.copy(alpha = 0.22f))
        com.armsx2.ui.theme.WindowStyle.Outline -> Color.Transparent
    }

/** A setting tile's edge in the chosen window style; see [windowTileColor]. */
@Composable
fun windowTileBorder(): BorderStroke = when (com.armsx2.ui.theme.InterfacePreferences.window.value) {
    com.armsx2.ui.theme.WindowStyle.Solid, com.armsx2.ui.theme.WindowStyle.SeeThrough ->
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.46f))
    com.armsx2.ui.theme.WindowStyle.Glass -> BorderStroke(
        1.dp,
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.10f))),
    )
    com.armsx2.ui.theme.WindowStyle.Outline -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f))
    com.armsx2.ui.theme.WindowStyle.Glow -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f))
}

@Composable
fun RoundAction(
    glyph: String,
    description: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    framed: Boolean = true,
    buttonSize: Dp = 42.dp,
    buttonShape: Shape = CircleShape,
    subtleFrame: Boolean = false,
    glyphColor: Color? = null,
) {
    val psOne = com.armsx2.ui.theme.InterfacePreferences.psOne
    val shape = if (psOne) CircleShape else buttonShape
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val highlighted = selected || (focused &&
        !com.armsx2.ui.settings.SettingsControllerNav.hasSelection() &&
        com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value == null &&
        !com.armsx2.ui.home.LibraryKeyboard.visible.value &&
        !com.armsx2.ui.settingshub.SettingsSearch.visible.value)
    val actionBorder = if (framed || psOne) BorderStroke(
        1.dp,
        MaterialTheme.colorScheme.outline.copy(alpha = if (subtleFrame) 0.30f else 0.58f),
    ) else null
    val actionColor = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        psOne -> MaterialTheme.colorScheme.surfaceVariant
        framed -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (subtleFrame) 0.58f else 1f)
        else -> Color.Transparent
    }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        modifier = Modifier
            .size(buttonSize)
            .semantics { contentDescription = description }
            .selectionOutline(highlighted, shape),
        shape = shape,
        color = actionColor,
        border = actionBorder,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                // Empirical nudge. Font metrics alone don't land these glyphs on the optical
                // centre: arrows and symbols like ← ↺ ⌕ carry no descender, so their ink sits
                // above the baseline-derived box centre and they read low once the box itself is
                // centred. Removing the font padding (below) fixes the box; this fixes the ink.
                // Tuned against the back arrow, which is the most-looked-at of the set.
                modifier = Modifier.offset(y = (-1.5).dp),
                text = glyph,
                color = glyphColor
                    ?: if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                fontSize = when {
                    glyph.length >= 3 -> 13.sp
                    glyph.length == 2 -> 18.sp
                    else -> 22.sp
                },
                fontWeight = FontWeight.Bold,
                // The Box centres the text's LAYOUT BOX, but Android pads that box with the
                // font's full ascent/descent by default, so a glyph with no descender (←, ↑, ⌕)
                // doesn't land where the eye expects. Dropping the font padding is the part of
                // this that is unambiguously right. A first attempt also added
                // LineHeightStyle(Center + Trim.Both) on top, which overshot and pushed the
                // arrow BELOW centre — trimming the leading and re-centring double-corrects.
                style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
            )
        }
    }
}

@Composable
fun SectionTitle(title: String, detail: String? = null, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun StatusChip(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

/** Tappable search bar — deliberately NOT an editable TextField, so it never summons the Android
 *  system IME. Tapping it (or the controller's A on the Search zone) opens the app's own D-pad +
 *  touch keyboard (LibraryKeyboard), which owns and edits the query. Shows the current query, or
 *  the placeholder when empty; mirrors the old field's look (rounded, leading ⌕, selected border). */
@Composable
fun SearchField(
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    selected: Boolean = false,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(56.dp).selectionOutline(selected, RoundedCornerShape(18.dp)).padFocusRing(RoundedCornerShape(18.dp)),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⌕", fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
            Text(
                text = value.ifEmpty { placeholder },
                color = if (value.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun EmptyState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            ArmsLogo(showWordmark = false)
            Spacer(Modifier.height(18.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(18.dp))
                OutlinedButton(
                    modifier = Modifier.padFocusRing(RoundedCornerShape(14.dp)),
                    onClick = onAction,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

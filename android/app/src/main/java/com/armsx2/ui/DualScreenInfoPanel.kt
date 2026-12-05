package com.armsx2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.EmuState
import com.armsx2.EnglishTitles
import com.armsx2.PlayTime
import com.armsx2.runtime.MainActivityRuntime
import kotlinx.coroutines.delay

/**
 * Title, play time and achievement progress for the running game, drawn on the second screen
 * UNDER the touch controls, over the game's fan art. No box art: once a game is running the
 * second screen shows fan art only. It sits in the top-middle gap the default layout leaves between
 * the shoulder buttons and above the sticks; because it is beneath the controls and takes no input,
 * a custom layout that puts a button over it still gets every press.
 */
@Composable
fun DualScreenInfoPanel() {
    val game = MainActivityRuntime.currentGame.value ?: return
    val state = MainActivityRuntime.eState.value
    if (state != EmuState.RUNNING && state != EmuState.PAUSED) return
    // A game opened from a file link has no library serial; the core still knows it.
    val serial = game.serial?.takeIf { it.isNotBlank() }
        ?: runCatching { kr.co.iefriends.pcsx2.NativeApp.getGameSerial() }.getOrNull()?.takeIf { it.isNotBlank() }

    // Live play time: the stored total only grows when a session ends, so tick it here.
    val played by produceState(PlayTime.totalSecondsIncludingSession(serial), serial) {
        while (true) {
            value = PlayTime.totalSecondsIncludingSession(serial)
            delay(PLAY_TIME_TICK_MS)
        }
    }
    PlayTime.revision.value // re-read achievements when the runtime records new figures
    val achievements = PlayTime.achievements(serial)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Keep clear of the default shoulder buttons and D-pad / face clusters at the sides.
        val panelWidth = (maxWidth * 0.46f).coerceAtMost(300.dp)
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 20.dp)
                .widthIn(max = panelWidth)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0x33FFFFFF))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Text(
                game.displayTitle(EnglishTitles.enabled.value),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val playedText = PlayTime.formatPlayed(played)
            if (playedText.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("⏱ $playedText", color = Color(0xCCFFFFFF), fontSize = 13.sp)
            }
            if (achievements != null) {
                Spacer(Modifier.height(2.dp))
                val hardcore = if (achievements.hardcore > 0) "  ·  HC ${achievements.hardcore}" else ""
                Text(
                    "🏆 ${achievements.softcore} / ${achievements.total}$hardcore",
                    color = Color(0xCCFFFFFF),
                    fontSize = 13.sp,
                )
            }
        }
    }
}

private const val PLAY_TIME_TICK_MS = 30_000L

/** Box art is the 3D jewel-case render the library uses, which is square; a narrower box crops it. */
private const val COVER_ASPECT = 1f

/**
 * Out of a game: art for the library's highlighted game on the second screen. Follows the selector
 * as the D-pad moves it through the grid or the Recently Played row; blank when nothing is
 * highlighted (settings, manager screens, an empty library).
 */
@Composable
fun DualScreenLibraryCover() {
    val game = com.armsx2.ui.home.HomeInputController.highlightedGame() ?: return
    when (com.armsx2.runtime.DualScreen.libraryArtStyle.value) {
        com.armsx2.runtime.DualScreen.LibraryArtStyle.FAN_ART -> FanArtCover(game)
        com.armsx2.runtime.DualScreen.LibraryArtStyle.BOX_ART_FILL -> FullScreenLibraryCover(game)
        com.armsx2.runtime.DualScreen.LibraryArtStyle.BOX_ART_CENTRED -> CentredLibraryCover(game)
    }
}

/**
 * In a game: the running game's fan art filling the second screen for as long as it plays, with no
 * title over it. Never box art: a game with no fan art (or whose image cannot download) leaves the
 * screen black. Black between games too.
 */
@Composable
fun DualScreenGameArt() {
    val game = MainActivityRuntime.currentGame.value
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (game != null) FanArtCover(game, showTitle = false, boxArtFallback = false)
    }
}

/** What [rememberFanArt] knows about a game's fan art. */
private sealed interface FanArt {
    /** Still finding out (only while a player's own SteamGridDB key is being asked). */
    data object Pending : FanArt
    /** None to show: box art stands in. */
    data object None : FanArt
    data class Image(val url: String) : FanArt
}

/**
 * [game]'s fan art, one fixed image edge to edge (no slideshow), with the title along the bottom
 * when [showTitle]. It is the game's first LaunchBox fan art, known from the bundled index on the
 * first frame, so box art never shows first: the screen stays black until the image arrives
 * (instant once cached), which then appears as a still picture, with no fade or animation. Box art shows only for a game with no fan art, or when
 * the image cannot be downloaded.
 */
@Composable
private fun FanArtCover(game: com.armsx2.GameInfo, showTitle: Boolean = true, boxArtFallback: Boolean = true) {
    // Keyed on the game so nothing of the previous game's art is shown while this one's loads.
    androidx.compose.runtime.key(game.uri) {
        when (val art = rememberFanArt(game)) {
            FanArt.None ->
                if (boxArtFallback) FullScreenLibraryCover(game, showTitle)
                else Box(Modifier.fillMaxSize().background(Color.Black))
            FanArt.Pending -> Box(Modifier.fillMaxSize().background(Color.Black))
            is FanArt.Image -> Box(Modifier.fillMaxSize().background(Color.Black)) {
                val context = androidx.compose.ui.platform.LocalContext.current
                coil.compose.SubcomposeAsyncImage(
                    // Completely still: no fade-in (the app's image loader fades by default), and
                    // decoded as a plain bitmap so an animated GIF/WebP shows its first frame only.
                    model = coil.request.ImageRequest.Builder(context).data(art.url)
                        .crossfade(false)
                        .decoderFactory(coil.decode.BitmapFactoryDecoder.Factory())
                        .build(),
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    error = { if (boxArtFallback) FullScreenLibraryCover(game, showTitle = false) },
                )
                if (showTitle) BottomTitleStrip(game, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun rememberFanArt(game: com.armsx2.GameInfo): FanArt {
    val fanArtOn = com.armsx2.core.Ps1GameMedia.showFanArt.value
    val ownKey = com.armsx2.core.Ps1GameMedia.steamGridDbKey.value
    val fileName = game.uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
    // The bundled index answers on the main thread with no network.
    val immediate: FanArt? = androidx.compose.runtime.remember(fanArtOn, ownKey) {
        if (!fanArtOn) return@remember FanArt.None
        val urls = com.armsx2.core.Ps1GameMedia.launchBoxFanArtIfReady(game.title, fileName)
        when {
            urls == null -> null
            urls.isNotEmpty() -> FanArt.Image(urls.first())
            ownKey.isBlank() -> FanArt.None
            else -> null
        }
    }
    val art by produceState(immediate ?: FanArt.Pending, immediate) {
        if (immediate != null) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.armsx2.core.Ps1GameMedia.fanArt(game.title, fileName).firstOrNull()?.let { FanArt.Image(it) }
                ?: FanArt.None
        }
    }
    return art
}

/** Box art as large as fits, centred over the dimmed media slideshow. */
@Composable
private fun CentredLibraryCover(game: com.armsx2.GameInfo) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val media = rememberGameMedia(game)
        if (media.isNotEmpty()) {
            MediaCrossfade(media)
            // Dim it so the box art in front stays the subject.
            Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        }
        // As big as the screen allows: ~80% of the height, never wider than the screen.
        val coverHeight = minOf(maxHeight * 0.80f, maxWidth * 0.9f).coerceAtLeast(120.dp)
        val titleWidth = maxWidth * 0.9f
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Keyed on the game so a new cover loads fresh instead of cross-fading the old one.
            androidx.compose.runtime.key(game.uri) {
                Box(Modifier.height(coverHeight).width(coverHeight * COVER_ASPECT)) {
                    com.armsx2.ui.common.GameCoverArt(game, Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                game.displayTitle(EnglishTitles.enabled.value),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = titleWidth),
            )
        }
    }
}

/**
 * The highlighted game's box art edge to edge on the second screen, cropped to its shape, with the
 * title on a dark strip along the bottom.
 */
@Composable
private fun FullScreenLibraryCover(game: com.armsx2.GameInfo, showTitle: Boolean = true) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // Decode at the screen's own resolution (capped) so the art stays sharp at this size.
        val pixels = with(androidx.compose.ui.platform.LocalDensity.current) {
            maxOf(maxWidth, maxHeight).roundToPx()
        }.coerceIn(500, MAX_FULL_SCREEN_COVER_PX)
        // Keyed on the game so a new cover loads fresh instead of cross-fading the old one.
        androidx.compose.runtime.key(game.uri) {
            com.armsx2.ui.common.GameCoverArt(
                game,
                Modifier.fillMaxSize(),
                size = pixels,
                shape = androidx.compose.ui.graphics.RectangleShape,
            )
        }
        if (showTitle) BottomTitleStrip(game, Modifier.align(Alignment.BottomCenter))
    }
}

/** The game's title on a gradient strip, for art that fills the screen. */
@Composable
private fun BottomTitleStrip(game: com.armsx2.GameInfo, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(Color.Transparent, Color(0xD9000000)),
                ),
            )
            .padding(start = 16.dp, end = 16.dp, top = 36.dp, bottom = 14.dp),
    ) {
        Text(
            game.displayTitle(EnglishTitles.enabled.value),
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private const val MAX_FULL_SCREEN_COVER_PX = 1600

/**
 * Fan art and screenshots for [game] that actually load, fan art first. Waits for the selector to
 * settle before fetching, so skimming the library with the D-pad does not download media for every
 * cover it passes. Empty until then, and for a game with nothing to show.
 */
@Composable
private fun rememberGameMedia(game: com.armsx2.GameInfo): List<String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val snaps = com.armsx2.core.Ps1GameMedia.showSnaps.value
    val titles = com.armsx2.core.Ps1GameMedia.showTitles.value
    val fanArt = com.armsx2.core.Ps1GameMedia.showFanArt.value
    val key = com.armsx2.core.Ps1GameMedia.steamGridDbKey.value
    val media by produceState(emptyList<String>(), game.uri, snaps, titles, fanArt, key) {
        value = emptyList()
        delay(MEDIA_SETTLE_MS)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val fileName = game.uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
            val candidates = com.armsx2.core.Ps1GameMedia.fanArt(game.title, fileName) +
                com.armsx2.core.Ps1GameMedia.snapUrls(fileName, snaps, titles)
            val loader = coil.Coil.imageLoader(context)
            candidates.filter { url ->
                runCatching {
                    loader.execute(coil.request.ImageRequest.Builder(context).data(url).build()) is
                        coil.request.SuccessResult
                }.getOrDefault(false)
            }
        }
    }
    return media
}

/** [media] full-screen, cross-fading every few seconds. */
@Composable
private fun MediaCrossfade(media: List<String>) {
    val index by produceState(0, media) {
        value = 0
        while (media.size > 1) {
            delay(MEDIA_SLIDE_MS)
            value = (value + 1) % media.size
        }
    }
    androidx.compose.animation.Crossfade(
        targetState = media.getOrNull(index),
        animationSpec = androidx.compose.animation.core.tween(800),
        label = "dualScreenMedia",
    ) { url ->
        if (url != null) {
            coil.compose.AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private const val MEDIA_SETTLE_MS = 600L
private const val MEDIA_SLIDE_MS = 5_000L

package com.armsx2.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * What the second screen shows while Settings is open on the main one: the highlighted setting's
 * name and what it does (the explanations the settings rows themselves no longer show), changing
 * as the selection moves. Rows say what they are with [Register]; the open Settings screen says it
 * is open, and which page, with [Open].
 */
internal object SettingsHelp {
    /** A row's name and explanation, by its controller id. */
    data class Entry(val title: String, val text: String?)

    private val entries = mutableStateMapOf<String, Entry>()

    /** Settings screens open on the main screen; the second screen shows the help while above 0. */
    val openOnMain = mutableIntStateOf(0)

    /** The page open on the main screen (or Settings, on Big Picture's category menu). */
    val page = mutableStateOf("")

    fun entry(id: String?): Entry? = id?.let { entries[it] }

    /** Records what the row [id] is while it is on screen. */
    @Composable
    fun Register(id: String, title: String, text: String?) {
        if (LocalOnSecondScreen.current) return
        DisposableEffect(id, title, text) {
            entries[id] = Entry(title, text?.takeIf { it.isNotBlank() })
            onDispose { if (entries[id] == Entry(title, text?.takeIf { it.isNotBlank() })) entries.remove(id) }
        }
    }

    /** Marks a Settings screen on the main screen open while it is composed. */
    @Composable
    fun Open() {
        if (LocalOnSecondScreen.current) return
        DisposableEffect(Unit) {
            openOnMain.intValue++
            onDispose { openOnMain.intValue-- }
        }
    }
}

/** True inside the second screen's own window, whose Settings must not drive the help. */
internal val LocalOnSecondScreen = staticCompositionLocalOf { false }

/**
 * The second screen's half of Settings: the page's name small at the top, then in the middle the
 * highlighted setting's name large and what it does under it, sliding in as the selection moves. In Big
 * Picture it sits on Big Picture's own background and colours.
 */
@Composable
fun SettingsHelpPanel() {
    val bigPicture = com.armsx2.navigation.UiNavigator.bigPictureHome
    if (bigPicture) {
        com.armsx2.ui.bigpicture.BigPictureTheme { HelpContent(bigPicture = true) }
    } else {
        HelpContent(bigPicture = false)
    }
}

@Composable
private fun HelpContent(bigPicture: Boolean) {
    Box(Modifier.fillMaxSize()) {
        if (bigPicture) com.armsx2.ui.bigpicture.BigPictureBackdrop()
        val colors = MaterialTheme.colorScheme
        val selected = SettingsControllerNav.currentSelectedId()
        val entry = SettingsHelp.entry(selected)
        Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp)) {
            Text(
                SettingsHelp.page.value.uppercase(),
                color = colors.primary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            AnimatedContent(
                targetState = entry,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 }) togetherWith
                        (fadeOut(tween(140)) + slideOutVertically(tween(140)) { -it / 8 })
                },
                // The page name's room is kept at both ends, so this is the true middle of the screen.
                modifier = Modifier.fillMaxSize().padding(vertical = 30.dp),
                contentAlignment = Alignment.Center,
                label = "settings-help",
            ) { shown ->
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (shown != null) {
                        Text(
                            shown.title,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        shown.text?.let { text ->
                            Spacer(Modifier.height(18.dp))
                            Text(
                                text,
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Medium, lineHeight = 32.sp,
                                ),
                                textAlign = TextAlign.Center,
                                maxLines = 9,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Text(
                            SettingsHelp.page.value,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.displayMedium,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

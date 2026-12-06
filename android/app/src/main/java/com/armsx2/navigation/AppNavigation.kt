package com.armsx2.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import com.armsx2.ui.achievements.AchievementsScreen
import com.armsx2.ui.bios.BiosManagerScreen
import com.armsx2.ui.controls.ControllerManagerScreen
import com.armsx2.ui.about.AboutScreen
import com.armsx2.ui.friends.FriendsScreen
import com.armsx2.ui.home.HomeScreen
import com.armsx2.ui.memorycards.MemoryCardScreen
import com.armsx2.ui.language.LanguageScreen
import com.armsx2.ui.cheats.Ps1CheatsScreen
import com.armsx2.ui.saves.SaveManagerScreen
import com.armsx2.ui.settingshub.SettingsScreen

@Composable
fun AppNavigation() {
    // Before the route is read, so "Start in Big Picture" never shows the library first.
    androidx.compose.runtime.remember { com.armsx2.ui.bigpicture.BigPicturePreferences.applyAtStartup() }
    val route = UiNavigator.route.value
    val drawerOpen = UiNavigator.drawerOpen.value
    // Big Picture's music on every page of Big Picture mode. bigPictureHome only ever changes with
    // the route, so reading the route keeps this current.
    com.armsx2.ui.bigpicture.BigPictureMusicHost(
        inBigPicture = route == AppRoute.BigPicture || UiNavigator.bigPictureHome,
    )

    BackHandler(enabled = true) { UiNavigator.back() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedContent(
            targetState = route,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            transitionSpec = {
                val enter = fadeIn(
                    animationSpec = tween(
                        durationMillis = 260,
                        delayMillis = 70,
                        easing = EaseOut,
                    ),
                ) + scaleIn(
                    initialScale = 0.96f,
                    animationSpec = tween(
                        durationMillis = 260,
                        delayMillis = 70,
                        easing = EaseOut,
                    ),
                )
                val isReturning = targetState is AppRoute.Home || targetState is AppRoute.BigPicture ||
                    ((initialState is AppRoute.Language || initialState is AppRoute.About) &&
                        targetState is AppRoute.Settings)
                val exit = if (isReturning) {
                    fadeOut(
                        animationSpec = tween(
                            durationMillis = 110,
                            easing = EaseIn,
                        ),
                    ) + scaleOut(
                        targetScale = 1.0f,
                        animationSpec = tween(
                            durationMillis = 110,
                            easing = EaseIn,
                        ),
                    )
                } else {
                    ExitTransition.None
                }
                // A game's settings from Big Picture pull out of the top-left corner like a drawer,
                // over Big Picture, as the game's cover flies to that corner; closing them folds the
                // drawer back into the corner as the cover flies home. Part of the game settings
                // cover animation, and of screen transitions.
                val anim = com.armsx2.ui.AnimationPreferences
                val drawer = anim.coverFlight.value && anim.screenTransitions.value
                val target = targetState
                val initial = initialState
                val openingGame = drawer && initial == AppRoute.BigPicture &&
                    target is AppRoute.Settings && target.game != null
                val closingGame = drawer && target == AppRoute.BigPicture &&
                    initial is AppRoute.Settings && initial.game != null
                // The cover first lifts and flies into the corner over Big Picture; only once it has
                // landed does the page slide in from the left like a drawer. Closing slides it back
                // out to the left, then the cover flies home (see CoverFlightOverlay).
                val flight = com.armsx2.ui.bigpicture.CoverFlight
                val drawerEase = androidx.compose.animation.core.FastOutSlowInEasing
                val afterFlight = flight.LIFT_MS + flight.FLY_MS
                // Tucked away, the page sits just off the left side of the screen, and slides in
                // from there like a drawer (and back out to the left when closing).
                val tucked: (androidx.compose.ui.unit.IntSize) -> androidx.compose.ui.unit.IntOffset = { full ->
                    androidx.compose.ui.unit.IntOffset(-full.width, 0)
                }
                when {
                    openingGame -> (
                        androidx.compose.animation.slideIn(
                            tween(flight.DRAWER_MS, delayMillis = afterFlight, easing = drawerEase),
                            tucked,
                        ) +
                            // Unseen while the cover is still flying in.
                            fadeIn(tween(60, delayMillis = afterFlight)) togetherWith
                            // Big Picture stays under the drawer until it has slid right out.
                            fadeOut(tween(120, delayMillis = afterFlight + flight.DRAWER_MS))
                        ).apply { targetContentZIndex = 1f }.using(SizeTransform(clip = false))
                    closingGame -> (
                        androidx.compose.animation.EnterTransition.None togetherWith (
                            androidx.compose.animation.slideOut(tween(flight.DRAWER_MS, easing = drawerEase), tucked) +
                                fadeOut(tween(60, delayMillis = flight.DRAWER_MS - 60))
                            )
                        // The drawer slides back over Big Picture, which is already underneath.
                        ).apply { targetContentZIndex = -1f }.using(SizeTransform(clip = false))
                    // Settings > Customisation > Animations: with screen transitions off, switch at once.
                    anim.screenTransitions.value -> (enter togetherWith exit).using(SizeTransform(clip = false))
                    else -> (androidx.compose.animation.EnterTransition.None togetherWith ExitTransition.None)
                        .using(SizeTransform(clip = false))
                }
            },
            label = "app-route",
        ) { destination ->
            when (destination) {
                AppRoute.Home -> HomeScreen(
                    onOpenMenu = { UiNavigator.drawerOpen.value = true },
                    onOpenGameSettings = { UiNavigator.navigate(AppRoute.Settings(game = it)) },
                )
                AppRoute.BigPicture -> com.armsx2.ui.bigpicture.BigPictureScreen()
                // From Big Picture, Settings takes its look and shows full pages instead of tabs.
                is AppRoute.Settings -> if (UiNavigator.bigPictureHome) {
                    com.armsx2.ui.bigpicture.BigPictureTheme {
                        SettingsScreen(
                            initialCategory = destination.category,
                            game = destination.game,
                            onBack = UiNavigator::home,
                            onOpenAbout = { UiNavigator.navigate(AppRoute.About) },
                            pages = true,
                        )
                    }
                } else {
                    SettingsScreen(
                        initialCategory = destination.category,
                        game = destination.game,
                        onBack = UiNavigator::home,
                        onOpenAbout = { UiNavigator.navigate(AppRoute.About) },
                    )
                }
                is AppRoute.BiosManager -> BiosManagerScreen(onBack = { UiNavigator.back() }, game = destination.game)
                AppRoute.GameManager -> com.armsx2.ui.games.GameManagerScreen(
                    onBack = UiNavigator::home,
                )
                AppRoute.MemoryCardManager -> MemoryCardScreen(onBack = { UiNavigator.back() })
                AppRoute.SaveManager -> SaveManagerScreen(onBack = { UiNavigator.back() })
                AppRoute.ControllerManager -> ControllerManagerScreen(onBack = UiNavigator::home)
                // Cheats. Was the lifted PS2 Patch Manager (PNACH, PS2 serials, five empty
                // NativeApp stubs behind every apply button); it is gone.
                AppRoute.PatchManager -> Ps1CheatsScreen(onBack = UiNavigator::home)
                AppRoute.Achievements -> AchievementsScreen(onBack = UiNavigator::home)
                AppRoute.Language -> LanguageScreen(
                    onBack = { UiNavigator.navigate(AppRoute.Settings(SettingsCategory.General)) },
                )
                // Back goes to the library, like every other drawer destination (Memory Cards,
                // Controls, Patches...). It used to return to the Settings tab, which was already
                // odd and became simply wrong once About moved out of the settings tab strip and
                // into the drawer — you were sent to a screen you had not come from.
                AppRoute.Friends -> FriendsScreen(onBack = UiNavigator::home)
                AppRoute.About -> AboutScreen(onBack = UiNavigator::home)
                AppRoute.Manual -> com.armsx2.ui.manual.ManualScreen(onBack = UiNavigator::home)
            }
        }

        // Big Picture's game cover flying into (and back out of) the game's settings, over every
        // screen so it can travel between them.
        com.armsx2.ui.bigpicture.CoverFlightOverlay(route)

        NavigationDrawer(
            visible = drawerOpen,
            selected = route,
            onDismiss = { UiNavigator.drawerOpen.value = false },
            onNavigate = UiNavigator::navigate,
        )
    }
}

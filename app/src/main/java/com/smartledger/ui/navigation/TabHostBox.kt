package com.smartledger.ui.navigation

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** The bottom bar already includes the system navigation inset. */
@Composable
internal fun Modifier.ledgerContentPadding(bottomBarPadding: Dp): Modifier =
    statusBarsPadding()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(bottom = bottomBarPadding)

/** Refresh on both tab entry and foregrounding, without restarting on data recomposition. */
@Composable
internal fun OnTabResumed(isActive: Boolean, refresh: suspend () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestRefresh by rememberUpdatedState(refresh)
    LaunchedEffect(lifecycle, isActive) {
        if (isActive) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { latestRefresh() }
    }
}

/** null activeRoute means a detail destination covers the entire shell. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TabHostBox(
    activeRoute: String?,
    mountedTabs: Set<String>,
    content: @Composable (route: String, isActive: Boolean) -> Unit
) {
    val focus = LocalFocusManager.current
    DisposableEffect(activeRoute, focus) {
        onDispose { if (activeRoute != null) focus.clearFocus(force = true) }
    }
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            mountedTabs.forEach { route ->
                key(route) {
                    val active = route == activeRoute
                    val hidden = if (active) Modifier else Modifier
                        .clearAndSetSemantics { }
                        .focusProperties {
                            canFocus = false
                            enter = { FocusRequester.Cancel }
                        }
                        .focusGroup()
                        .drawWithContent { }
                    Box(Modifier.layoutId(route).fillMaxSize().then(hidden)) {
                        content(route, active)
                        if (!active && route == MainTabShellState.HOME) {
                            // Intercept taps through gaps in the screen above the still-placed HUD.
                            Spacer(Modifier.matchParentSize().pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            })
                        }
                    }
                }
            }
        }
    ) { children, constraints ->
        // Never unplace or constrain the TextureView to the foreground tab's safe area.
        val home = children.first { it.layoutId == MainTabShellState.HOME }.measure(constraints)
        val foreground = if (activeRoute == null || activeRoute == MainTabShellState.HOME) null
            else children.first { it.layoutId == activeRoute }.measure(constraints)
        layout(constraints.maxWidth, constraints.maxHeight) {
            home.place(0, 0)
            foreground?.place(0, 0, zIndex = 1f)
        }
    }
}

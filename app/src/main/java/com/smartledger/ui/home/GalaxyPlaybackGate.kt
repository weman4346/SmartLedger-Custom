package com.smartledger.ui.home

/** Lifecycle pauses stop producers without hiding the last frame of the visible tab. */
internal class GalaxyPlaybackGate(
    val tabActive: Boolean,
    var lifecycleResumed: Boolean = false
) {
    val shouldRender: Boolean get() = tabActive && lifecycleResumed
    val textureVisible: Boolean get() = tabActive
}

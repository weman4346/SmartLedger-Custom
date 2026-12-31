package com.smartledger.ui.navigation

/** Only the selection needs saving. A new Activity mounts Home and the restored tab on demand. */
internal class MainTabShellState(
    initialTab: String = HOME,
    private val onSelectionChanged: (String) -> Unit = {}
) {
    companion object {
        const val HOME = "home"
        const val RECORD = "record"
        const val STATISTICS = "statistics"
        const val PROFILE = "profile"
        private val routes = setOf(HOME, RECORD, STATISTICS, PROFILE)
    }

    var activeTab: String = initialTab
        private set
    var mountedTabs: Set<String> = setOf(HOME, initialTab)
        private set

    init {
        require(initialTab in routes)
    }

    fun select(route: String) {
        require(route in routes) { "Unknown main tab: $route" }
        if (route == activeTab) return
        if (route !in mountedTabs) mountedTabs = mountedTabs + route
        activeTab = route
        onSelectionChanged(route)
    }

    /** A notification or bottom-bar tap must also close a detail above the selected tab. */
    fun openTab(route: String, currentRoute: String?, popToShell: () -> Unit) {
        require(route in routes)
        if (currentRoute != null && currentRoute != HOME) popToShell()
        select(route)
    }

    fun handleBack(): Boolean {
        if (activeTab == HOME) return false
        select(HOME)
        return true
    }
}

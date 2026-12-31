package com.smartledger.ui.navigation

import com.smartledger.ui.navigation.MainTabShellState.Companion.HOME
import com.smartledger.ui.navigation.MainTabShellState.Companion.PROFILE
import com.smartledger.ui.navigation.MainTabShellState.Companion.RECORD
import com.smartledger.ui.navigation.MainTabShellState.Companion.STATISTICS
import org.junit.Assert.*
import org.junit.Test

class MainTabShellStateTest {
    @Test fun startsWithOnlyHomeAndLeavesSystemBackUnhandled() {
        val tabs = MainTabShellState()
        assertEquals("home", tabs.activeTab)
        assertEquals(setOf("home"), tabs.mountedTabs)
        assertFalse(tabs.handleBack())
    }

    @Test fun lazyVisitsMountOnceAndKeepEveryVisitedTab() {
        val changes = mutableListOf<String>()
        val tabs = MainTabShellState { changes += it }
        tabs.select(PROFILE)
        assertEquals(setOf(HOME, PROFILE), tabs.mountedTabs)
        tabs.select(RECORD)
        assertEquals(setOf(HOME, PROFILE, RECORD), tabs.mountedTabs)
        tabs.select(STATISTICS)
        val mounted = tabs.mountedTabs
        repeat(100) { tabs.select(STATISTICS) }
        tabs.select(PROFILE)
        assertSame(mounted, tabs.mountedTabs)
        assertEquals(setOf("home", "profile", "record", "statistics"), mounted)
        assertEquals(listOf(PROFILE, RECORD, STATISTICS, PROFILE), changes)
    }

    @Test fun backAlwaysGoesDirectlyHomeWithoutUnmounting() {
        val tabs = MainTabShellState()
        for (tab in listOf(RECORD, STATISTICS, PROFILE)) {
            tabs.select(tab)
            val mounted = tabs.mountedTabs
            assertTrue(tabs.handleBack())
            assertEquals(HOME, tabs.activeTab)
            assertSame(mounted, tabs.mountedTabs)
            assertFalse(tabs.handleBack())
        }
    }

    @Test fun invalidSelectionNeverMutatesTheShellOrPopsNavigation() {
        val tabs = MainTabShellState(PROFILE)
        for (invalid in listOf("", "Record", "settings", "project/1")) {
            assertThrows(IllegalArgumentException::class.java) { tabs.select(invalid) }
            assertThrows(IllegalArgumentException::class.java) {
                tabs.openTab(invalid, "settings") { fail("unexpected pop") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { MainTabShellState("search") }
        assertEquals(PROFILE, tabs.activeTab)
        assertEquals(setOf(HOME, PROFILE), tabs.mountedTabs)
    }

    @Test fun recordIntentPopsNestedProjectBeforeChangingSelection() {
        val steps = mutableListOf<String>()
        val tabs = MainTabShellState(STATISTICS) { steps += it }
        tabs.openTab(RECORD, "project/{projectId}/add") { steps += "pop" }
        assertEquals(listOf("pop", RECORD), steps)
        assertEquals(RECORD, tabs.activeTab)
        assertEquals(setOf(HOME, RECORD, STATISTICS), tabs.mountedTabs)
    }

    @Test fun homeIntentsCloseDetailsEvenWhenHomeWasAlreadySelected() {
        val tabs = MainTabShellState()
        var pops = 0
        tabs.openTab(HOME, "search") { pops++ }
        tabs.select(PROFILE)
        tabs.openTab(HOME, "settings") { pops++ }
        assertEquals(2, pops)
        assertEquals(HOME, tabs.activeTab)
        assertTrue(PROFILE in tabs.mountedTabs)
    }

    @Test fun coldAndWarmRecordRequestsAndSaveKeepTheRootEntry() {
        val tabs = MainTabShellState()
        tabs.openTab(RECORD, null) { fail("no graph yet") }
        assertEquals(RECORD, tabs.activeTab)
        tabs.openTab(RECORD, HOME) { fail("already at root") }
        tabs.select(HOME)
        assertEquals(HOME, tabs.activeTab)
        assertEquals(setOf(HOME, RECORD), tabs.mountedTabs)
    }

    @Test fun restoredSelectionRetainsTheSourceTabUnderADetail() {
        val restored = MainTabShellState(STATISTICS)
        assertEquals(STATISTICS, restored.activeTab)
        assertEquals(setOf(HOME, STATISTICS), restored.mountedTabs)
        restored.openTab(STATISTICS, "project/{projectId}") { /* pop only the detail */ }
        assertEquals(STATISTICS, restored.activeTab)
        assertTrue(restored.handleBack())
    }
}

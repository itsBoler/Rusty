package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceStateTest {
    @Test
    fun roundTripsWorkspaceState() {
        val state = WorkspaceState(
            tabs = listOf(
                TabState("src/main.rs", 5, 9, 120, 4),
                TabState("Cargo.toml", 0, 0, 0, 0),
            ),
            activeTab = "src/main.rs",
            expandedFolders = setOf("src", "src/utils"),
            terminalOpen = true,
            terminalCollapsed = false,
            terminalFraction = 0.55f,
            terminalMaximized = false,
            terminalTab = "ai",
            wordWrap = true,
            fontSize = 16f,
            aiLogSeenLen = 42,
            graphicsMode = "fullscreen",
            graphicsSplitFraction = 0.6f,
            graphicsButtonX = 0.25f,
            graphicsButtonY = 0.7f,
            graphicsFpsOverlay = true,
            graphicsOrientationLocked = true,
        )
        val restored = WorkspaceState.fromJson(state.toJson())
        assertEquals(state, restored)
    }

    @Test
    fun corruptJsonFallsBackToDefaults() {
        val restored = WorkspaceState.fromJson("{not json")
        assertTrue(restored.tabs.isEmpty())
        assertTrue("src" in restored.expandedFolders)
        assertEquals(0.42f, restored.terminalFraction, 0.001f)
        assertEquals(13f, restored.fontSize, 0.001f)
    }
}

package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectsDiskWatcherTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun idlePollsDoNotRelistUntilProjectsOrRecentChange() {
        val manager = ProjectManager(tmp.root)
        val watcher = ProjectsDiskWatcher(manager)
        assertNotNull(watcher.poll())
        assertEquals(1, watcher.listCalls)
        repeat(50) { assertNull(watcher.poll()) }
        assertEquals(1, watcher.listCalls)

        val p = manager.create("one")
        val added = watcher.poll()
        assertNotNull(added)
        assertEquals(listOf("one"), added!!.projects.map { it.name })
        assertEquals(2, watcher.listCalls)

        manager.markOpened(p)
        val opened = watcher.poll()
        assertNotNull(opened)
        assertEquals(listOf("one"), opened!!.recent.map { it.name })
        assertEquals(3, watcher.listCalls)
    }
}

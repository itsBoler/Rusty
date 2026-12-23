package org.rusty.app.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpJobStoreTest {

    @Test
    fun logsArePaginatedWithStableSeqAndStreamFilter() {
        val store = McpJobStore(clock = { 1000L })
        val job = store.create("build", "p")
        assertEquals("job-1", job.id)
        repeat(5) { i -> store.appendLine(job.id, if (i % 2 == 0) "stdout" else "stderr", "line$i") }
        store.markRunning(job.id)
        store.markTerminal(job.id, McpJobStatus.SUCCEEDED, build = McpJobBuildSummary(success = true))
        val page = store.snapshotJson(job.id, offset = 1, limit = 2)!!
        assertEquals("succeeded", page.getString("status"))
        assertEquals(5, page.getJSONObject("logs").getInt("totalLines"))
        val lines = page.getJSONObject("logs").getJSONArray("lines")
        assertEquals(2, lines.length())
        assertEquals(2, lines.getJSONObject(0).getInt("seq"))
        assertEquals("line1", lines.getJSONObject(0).getString("text"))
        assertTrue(page.getJSONObject("logs").getBoolean("truncated"))
        assertEquals(3, page.getJSONObject("logs").getInt("nextOffset"))
        val stdout = store.snapshotJson(job.id, offset = 0, limit = 10, stream = "stdout")!!
        assertEquals(3, stdout.getJSONObject("logs").getInt("totalLines"))
        assertEquals(3, stdout.getJSONObject("logs").getJSONArray("lines").length())
        assertNull(store.snapshotJson("nope"))
    }

    @Test
    fun activeLookupAndHistoryBound() {
        val store = McpJobStore(maxJobs = 2, clock = { 1L })
        val a = store.create("build", "a")
        val b = store.create("run", "b")
        store.markRunning(a.id)
        assertNotNull(store.activeForProject("a"))
        assertNull(store.activeGlobal())
        store.markTerminal(a.id, McpJobStatus.CANCELLED)
        assertNull(store.activeForProject("a"))
        val c = store.create("warm_up", null)
        assertNotNull(store.activeGlobal())
        assertNotNull(store.get(b.id))
        assertNotNull(store.get(c.id))
        assertNull("oldest terminal job evicted", store.get(a.id))
        store.markTerminal(c.id, McpJobStatus.SUCCEEDED)
        assertFalse(c.status == McpJobStatus.QUEUED)
    }
}

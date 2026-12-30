package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EditorBufferStoreTest {

    @Test
    fun keepsSnapshotAcrossActivityRecreationAndClears() {
        EditorBufferStore.clear()
        val state = EditorBufferStore.State(
            project = "p",
            path = "src/main.rs",
            editorText = "restored human text",
            savedText = "AI disk text",
            notice = EditorSync.NOTICE_DISCARDED,
            fileMissing = false,
            snapshotText = "human text",
            snapshotDiskText = "AI disk text",
            snapshotPath = "src/main.rs",
        )
        EditorBufferStore.save(state)
        assertNotNull(EditorBufferStore.get("p"))
        assertEquals("human text", EditorBufferStore.get("p")!!.snapshotText)
        assertNull(EditorBufferStore.get("other"))
        EditorBufferStore.clear()
        assertNull(EditorBufferStore.get("p"))
    }

    @Test
    fun separateProjectsKeepSeparateUnsavedBuffers() {
        EditorBufferStore.clear()
        val a = EditorBufferStore.State("a", "src/main.rs", "draft A", "saved A", "", false, null, null, null)
        val b = EditorBufferStore.State("b", "src/main.rs", "draft B", "saved B", "", false, null, null, null)
        EditorBufferStore.save(a)
        EditorBufferStore.save(b)
        assertEquals("draft A", EditorBufferStore.get("a")!!.editorText)
        assertEquals("draft B", EditorBufferStore.get("b")!!.editorText)
        EditorBufferStore.clear("a")
        assertNull(EditorBufferStore.get("a"))
        assertNotNull(EditorBufferStore.get("b"))
        EditorBufferStore.clear()
    }
}

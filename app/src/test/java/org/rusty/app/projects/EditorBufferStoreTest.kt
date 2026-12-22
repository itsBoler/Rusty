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
}

package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSyncTest {

    @Test
    fun cleanBufferReloadsSilentlyWithNotice() {
        val r = EditorSync.observeDisk(
            diskText = "new disk",
            editorText = "old disk",
            savedText = "old disk",
            fileMissing = false,
            snapshotText = null,
            snapshotDiskText = null,
        )
        assertNotNull(r)
        assertEquals("new disk", r!!.editorText)
        assertEquals("new disk", r.savedText)
        assertEquals(EditorSync.NOTICE_RELOADED, r.notice)
        assertNull(r.snapshotText)
        assertFalse(r.fileMissing)
    }

    @Test
    fun unchangedDiskIsNoOp() {
        assertNull(
            EditorSync.observeDisk(
                diskText = "same",
                editorText = "same",
                savedText = "same",
                fileMissing = false,
                snapshotText = null,
                snapshotDiskText = null,
            ),
        )
        // Dirty buffer with unchanged disk must never be overwritten by the watcher.
        assertNull(
            EditorSync.observeDisk(
                diskText = "saved",
                editorText = "unsaved human edits",
                savedText = "saved",
                fileMissing = false,
                snapshotText = null,
                snapshotDiskText = null,
            ),
        )
    }

    @Test
    fun dirtyBufferAiWinsAndKeepsRestoreSnapshot() {
        val r = EditorSync.observeDisk(
            diskText = "AI version",
            editorText = "my unsaved version",
            savedText = "old saved",
            fileMissing = false,
            snapshotText = null,
            snapshotDiskText = null,
        )
        assertNotNull(r)
        assertEquals("AI version", r!!.editorText)
        assertEquals("AI version", r.savedText)
        assertEquals(EditorSync.NOTICE_DISCARDED, r.notice)
        assertEquals("my unsaved version", r.snapshotText)
        assertEquals("AI version", r.snapshotDiskText)
        assertTrue(
            EditorSync.canRestore(
                snapshotText = r.snapshotText,
                snapshotDiskText = r.snapshotDiskText,
                savedText = r.savedText,
                fileMissing = r.fileMissing,
            ),
        )
    }

    @Test
    fun secondDiskChangeClearsOldSnapshotAndAiWinsAgain() {
        val first = EditorSync.observeDisk(
            diskText = "AI v1",
            editorText = "human",
            savedText = "old",
            fileMissing = false,
            snapshotText = null,
            snapshotDiskText = null,
        )!!
        assertEquals("human", first.snapshotText)
        val second = EditorSync.observeDisk(
            diskText = "AI v2",
            editorText = first.editorText,
            savedText = first.savedText,
            fileMissing = first.fileMissing,
            snapshotText = first.snapshotText,
            snapshotDiskText = first.snapshotDiskText,
        )!!
        assertEquals("AI v2", second.editorText)
        assertNull("old snapshot must be cleared on a newer disk change", second.snapshotText)
        assertNull(second.snapshotDiskText)
        assertEquals(EditorSync.NOTICE_RELOADED, second.notice)
    }

    @Test
    fun missingFileKeepsEditorTextAndDisablesRestore() {
        val r = EditorSync.observeDisk(
            diskText = null,
            editorText = "unsaved",
            savedText = "saved",
            fileMissing = false,
            snapshotText = "old",
            snapshotDiskText = "old disk",
        )!!
        assertEquals("unsaved", r.editorText)
        assertEquals("saved", r.savedText)
        assertEquals(EditorSync.NOTICE_REMOVED, r.notice)
        assertTrue(r.fileMissing)
        assertNull(r.snapshotText)
        assertFalse(EditorSync.canRestore(r.snapshotText, r.snapshotDiskText, r.savedText, r.fileMissing))
        assertNull(
            EditorSync.observeDisk(
                diskText = null,
                editorText = r.editorText,
                savedText = r.savedText,
                fileMissing = true,
                snapshotText = null,
                snapshotDiskText = null,
            ),
        )
    }

    @Test
    fun clampSelectionKeepsCursorInsideNewText() {
        assertEquals(5 to 5, EditorSync.clampSelection(100, 100, 5))
        assertEquals(2 to 4, EditorSync.clampSelection(4, 2, 10))
        assertFalse(EditorSync.isDirty("same", "same"))
        assertTrue(EditorSync.isDirty("a", "b"))
    }
}

package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorAutosaveTest {
    @Test
    fun cleanBufferDoesNotWrite() {
        var writes = 0
        val r = EditorAutosave.saveIfDirty("same", "same", fileMissing = false) { writes++ }
        assertTrue(r.ok)
        assertFalse(r.wrote)
        assertNull(r.error)
        assertEquals(0, writes)
    }

    @Test
    fun dirtyBufferWrites() {
        var writes = 0
        val r = EditorAutosave.saveIfDirty("new", "old", fileMissing = false) { writes++ }
        assertTrue(r.ok)
        assertTrue(r.wrote)
        assertNull(r.error)
        assertEquals(1, writes)
    }

    @Test
    fun dirtyMissingFileIsNeverOverwritten() {
        var writes = 0
        val r = EditorAutosave.saveIfDirty("new", "old", fileMissing = true) { writes++ }
        assertFalse(r.ok)
        assertFalse(r.wrote)
        assertEquals("file removed from disk", r.error)
        assertEquals(0, writes)
    }

    @Test
    fun writeFailureReturnsError() {
        val r = EditorAutosave.saveIfDirty("new", "old", fileMissing = false) {
            throw java.io.IOException("disk full")
        }
        assertFalse(r.ok)
        assertFalse(r.wrote)
        assertEquals("disk full", r.error)
    }
}

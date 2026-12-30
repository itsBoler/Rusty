package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorSearchLogicTest {
    @Test
    fun parseLineTargetAcceptsLineAndLineColumn() {
        assertEquals(42 to 1, EditorSearchLogic.parseLineTarget("42"))
        assertEquals(42 to 7, EditorSearchLogic.parseLineTarget(" 42 : 7 "))
        assertNull(EditorSearchLogic.parseLineTarget(""))
        assertNull(EditorSearchLogic.parseLineTarget("0"))
        assertNull(EditorSearchLogic.parseLineTarget("2:0"))
        assertNull(EditorSearchLogic.parseLineTarget("1:2:3"))
        assertNull(EditorSearchLogic.parseLineTarget("abc"))
    }

    @Test
    fun offsetForLineColumnClampsToLineEnd() {
        val text = "ab\ncde\nf"
        assertEquals(0, EditorSearchLogic.offsetForLineColumn(text, 1, 1))
        assertEquals(2, EditorSearchLogic.offsetForLineColumn(text, 1, 99))
        assertEquals(3, EditorSearchLogic.offsetForLineColumn(text, 2, 1))
        assertEquals(6, EditorSearchLogic.offsetForLineColumn(text, 2, 99))
        assertEquals(7, EditorSearchLogic.offsetForLineColumn(text, 99, 1))
    }

    @Test
    fun findMatchesHonoursCaseAndWholeWord() {
        val text = "score = Score + scorer\nscore += 1"
        val insensitive = EditorSearchLogic.findMatches(text, "score", caseSensitive = false, wholeWord = false)
        assertEquals(4, insensitive.size)
        assertEquals(1, insensitive[0].line)
        assertEquals(1, insensitive[0].column)
        assertEquals(2, insensitive[3].line)

        val sensitive = EditorSearchLogic.findMatches(text, "score", caseSensitive = true, wholeWord = false)
        assertEquals(3, sensitive.size)

        val whole = EditorSearchLogic.findMatches(text, "score", caseSensitive = false, wholeWord = true)
        assertEquals(3, whole.size)
        assertEquals("score = Score + scorer", whole[0].lineText)
    }

    @Test
    fun replaceAllHonoursOptions() {
        val text = "score = Score + scorer\nscore += 1"
        assertEquals(
            "points = points + pointsr\npoints += 1",
            EditorSearchLogic.replaceAll(text, "score", "points", caseSensitive = false, wholeWord = false),
        )
        assertEquals(
            "points = Score + scorer\npoints += 1",
            EditorSearchLogic.replaceAll(text, "score", "points", caseSensitive = true, wholeWord = true),
        )
    }

    @Test
    fun parseFileLocationFindsLineAndColumn() {
        val loc = EditorSearchLogic.parseFileLocation("error: --> src/main.rs:12:7")
        assertEquals("src/main.rs", loc?.path)
        assertEquals(12, loc?.line)
        assertEquals(7, loc?.column)
        val noCol = EditorSearchLogic.parseFileLocation("src/game.rs:3: expected")
        assertEquals(3, noCol?.line)
        assertNull(noCol?.column)
        assertNull(EditorSearchLogic.parseFileLocation("nothing here"))
        assertNull(EditorSearchLogic.parseFileLocation("src/main.txt:2:1"))
    }

    @Test
    fun searchFilesReturnsPathAndMatchWithLimit() {
        val files = listOf(
            "src/main.rs" to "let score = 0;\nlet score2 = score;\n",
            "src/game.rs" to "pub score: u32,\n",
        )
        val hits = EditorSearchLogic.searchFiles(files, "score", caseSensitive = true, wholeWord = true)
        assertEquals(listOf("src/main.rs", "src/main.rs", "src/game.rs"), hits.map { it.first })
        assertEquals(1, hits[0].second.line)
        assertEquals(5, hits[0].second.column)
        assertEquals(2, hits[1].second.line)
        assertEquals(1, EditorSearchLogic.searchFiles(files, "score", true, true, totalLimit = 1).size)
    }
}

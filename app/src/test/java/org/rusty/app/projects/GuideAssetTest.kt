package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideAssetTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$rel not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun bundledGuideMatchesDocsGuide() {
        val docs = repoFile("docs/rusty-guide.md")
        val asset = repoFile("app/src/main/res/raw/rusty_guide.md")
        assertTrue(docs.length() > 1000)
        assertEquals(docs.readText(), asset.readText())
    }
}

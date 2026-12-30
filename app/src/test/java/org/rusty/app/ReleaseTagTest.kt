package org.rusty.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseTagTest {
    private fun script(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "tools/release_tag.sh")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("tools/release_tag.sh not found from ${System.getProperty("user.dir")}")
    }

    private fun classify(tag: String): String {
        val pb = ProcessBuilder("bash", script().absolutePath, tag).redirectErrorStream(true)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText().trim()
        assertEquals("release_tag.sh failed for $tag: $out", 0, p.waitFor())
        return out
    }

    @Test
    fun tagPushPrereleaseClassification() {
        assertEquals("true", classify("v1.0.0-rc.1"))
        assertEquals("true", classify("v1.0.0-beta.2"))
        assertEquals("true", classify("v1.0.0-alpha"))
        assertEquals("true", classify("v0.3.31-ui"))
        assertEquals("false", classify("v1.0.0"))
        assertEquals("false", classify("v0.4.0"))
    }
}

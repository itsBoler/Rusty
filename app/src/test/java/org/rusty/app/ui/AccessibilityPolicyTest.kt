package org.rusty.app.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityPolicyTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("$rel not found")
    }

    @Test
    fun interactiveUiFilesUse48dpTargetsAndWrappedStatus() {
        val ui = repoFile("app/src/main/java/org/rusty/app/ui")
        val offenders = mutableListOf<String>()
        ui.listFiles().orEmpty().filter { it.name.endsWith(".kt") }.forEach { f ->
            val text = f.readText()
            if (Regex("size\\((44|34)\\.dp\\)").containsMatchIn(text)) {
                offenders += "${f.name}: small icon target"
            }
            if (Regex("heightIn\\(min = (36|38|40)\\.dp\\)").containsMatchIn(text)) {
                offenders += "${f.name}: button target below 48dp"
            }
        }
        assertTrue("touch-target offenders: $offenders", offenders.isEmpty())
        val panel = repoFile("app/src/main/java/org/rusty/app/ui/TerminalPanel.kt").readText()
        val collapsed = panel.substringAfter("fun TerminalCollapsedBar").substringBefore("@Composable")
        assertTrue("collapsed status must wrap on large fonts", collapsed.contains("maxLines = 2"))
    }
}

package org.rusty.app.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignTokenTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("$rel not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun strayHexColorsLiveOnlyInRustyTheme() {
        val ui = repoFile("app/src/main/java/org/rusty/app/ui")
        val offenders = ui.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".kt") && it.name != "RustyTheme.kt" }
            .flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    if (line.contains("Color(0x") || line.contains("Color.parseColor(")) {
                        "${f.name}:${i + 1}: ${line.trim()}"
                    } else {
                        null
                    }
                }
            }
        assertTrue("stray hex colors outside RustyTheme: $offenders", offenders.isEmpty())
        val views = repoFile("app/src/main/java/org/rusty/app/GraphicsViewportViews.kt").readText()
        assertFalse("GraphicsViewportViews must use RustyPalette tokens", views.contains("Color.parseColor"))
    }

    @Test
    fun sharedDimensionsMatchDesignRules() {
        assertEquals(16f, RustyDimens.ScreenMargin.value)
        assertEquals(14f, RustyDimens.CardPadding.value)
        assertEquals(48f, RustyDimens.TouchTarget.value)
        assertEquals(48f, RustyDimens.ButtonHeight.value)
    }

    @Test
    fun stringResourcesUseValidAndroidNames() {
        val xml = repoFile("app/src/main/res/values/strings.xml").readText()
        val keys = Regex("<string name=\"([^\"]+)\"").findAll(xml).map { it.groupValues[1] }.toList()
        val javaKeywords = setOf(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
            "null",
        )
        val invalid = keys.filter { key ->
            !Regex("[a-z][a-z0-9_]*").matches(key) || key in javaKeywords
        }
        assertTrue("invalid resource names: $invalid", invalid.isEmpty())
    }
}

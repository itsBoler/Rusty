package org.rusty.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRulesTest {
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
    fun manifestReferencesBackupAndDataExtractionRules() {
        val manifest = repoFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"true\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }

    @Test
    fun backupRulesExcludeToolchainCachesAndMcpToken() {
        val required = listOf(
            "rusty/toolchain",
            "rusty/target",
            "rusty/project-target",
            "rusty/standard-warm",
            "rusty/analyzer-target",
            "rusty/cargo",
            "rusty/mcp/token",
            "validation",
        )
        val backup = repoFile("app/src/main/res/xml/backup_rules.xml").readText()
        val extraction = repoFile("app/src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(backup.contains("<full-backup-content>"))
        assertTrue(extraction.contains("<data-extraction-rules>"))
        assertTrue(extraction.contains("<cloud-backup>"))
        assertTrue(extraction.contains("<device-transfer>"))
        for (path in required) {
            assertTrue("backup_rules missing $path", backup.contains("path=\"$path\""))
            assertTrue("data_extraction_rules missing $path", extraction.contains("path=\"$path\""))
        }
        assertFalse("MCP token must never be backed up", !backup.contains("rusty/mcp/token"))
    }
}

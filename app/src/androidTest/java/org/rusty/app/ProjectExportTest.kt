package org.rusty.app

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.export.ExportMeta
import org.rusty.app.export.ProjectExporter
import org.rusty.app.projects.ProjectManager

/** End-to-end check that a project can be repackaged and signed into a parseable APK. */
@RunWith(AndroidJUnit4::class)
class ProjectExportTest {
    @Test
    fun exportsProjectAsParseableSignedApk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val programLib = File(nativeDir, "libhello.so")
        assertTrue("bundled libhello.so missing", programLib.isFile)

        val root = File(context.filesDir, "export-test-projects")
        root.deleteRecursively()
        val manager = ProjectManager(root)
        val project = manager.create("export_demo", ProjectManager.Template.TerminalHello)
        File(project.dir, "assets").mkdirs()
        File(project.dir, "assets/hello.txt").writeText("asset-body")

        val abi = when {
            android.os.Build.SUPPORTED_ABIS.any { it.startsWith("arm64") } -> "arm64-v8a"
            android.os.Build.SUPPORTED_ABIS.any { it.startsWith("x86_64") } -> "x86_64"
            else -> android.os.Build.SUPPORTED_ABIS[0]
        }
        val apk = ProjectExporter.export(context, project, programLib, abi)
        assertTrue(apk.isFile)
        assertTrue("APK unexpectedly small: ${apk.length()}", apk.length() > 1_000_000)
        val packageName = ProjectExporter.exportPackageName(project.name)
        assertEquals("${projectManagerSanitized(project.name)}.apk", apk.name)

        ZipFile(apk).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue("missing AndroidManifest.xml", "AndroidManifest.xml" in names)
            assertTrue("missing project library", "lib/$abi/${ProjectExporter.EXPORT_LIBRARY}" in names)
            assertTrue("missing export metadata", "assets/${ExportMeta.ASSET_NAME}" in names)
            assertTrue("missing project asset", "assets/rusty-project/assets/hello.txt" in names)
            assertFalse("old signature left behind", names.any { it.startsWith("META-INF/") && (it.endsWith(".SF") || it.endsWith(".RSA") || it.endsWith(".MF")) })
            val meta = ExportMeta.fromJson(
                zip.getInputStream(zip.getEntry("assets/${ExportMeta.ASSET_NAME}")).readBytes().toString(Charsets.UTF_8),
            )
            assertEquals("terminal", meta.kind)
            assertEquals(project.name, meta.name)
            assertEquals(packageName, meta.packageName)
        }

        val info = context.packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SIGNING_CERTIFICATES or
                PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS,
        )
        assertNotNull("PackageManager could not parse exported APK", info)
        assertEquals(packageName, info!!.packageName)
        assertEquals("org.rusty.app.RustyApp", info.applicationInfo?.className)
        assertEquals(
            project.name,
            context.packageManager.getApplicationLabel(info.applicationInfo!!).toString(),
        )
        val launcher = info.activities?.firstOrNull { it.name == "org.rusty.app.MainActivity" }
        assertNotNull("exported APK has no MainActivity", launcher)
        assertTrue(launcher!!.exported)
        val signing = info.signingInfo
        if (signing != null) {
            assertTrue(signing.hasMultipleSigners() || signing.apkContentsSigners.isNotEmpty())
        }
        val oldPackage = context.packageName
        val leakedPermissions = (info.permissions ?: emptyArray())
            .map { it.name }
            .filter { it == oldPackage || it.startsWith("$oldPackage.") }
        assertTrue("old-package permission leaked: $leakedPermissions", leakedPermissions.isEmpty())
        val leakedAuthorities = (info.providers ?: emptyArray())
            .mapNotNull { it.authority }
            .flatMap { it.split(';') }
            .filter { it == oldPackage || it.startsWith("$oldPackage.") }
        assertTrue("old-package provider authority leaked: $leakedAuthorities", leakedAuthorities.isEmpty())
    }

    private fun projectManagerSanitized(name: String): String = ProjectManager.sanitize(name)
}

package org.rusty.app.mcp

import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import android.content.ComponentCallbacks2
import android.content.Context
import org.rusty.app.RustyApp
import org.rusty.app.UiProbe
import org.rusty.app.benchmark.TestScreenWake
import org.rusty.app.benchmark.UserActivity
import org.rusty.app.projects.ProjectBusyRegistry

/** Token-protected deterministic test fixtures for run.sh m2a (not MCP tools). */
interface McpTestFixture {
    fun busyAcquire(project: String, kind: String): Boolean
    fun busyRelease(project: String): Boolean
    fun busyKind(project: String): String?
    fun createSymlink(project: String, path: String, target: String): Boolean
    fun writeRaw(project: String, path: String, base64: String): Boolean
    fun writeSized(project: String, path: String, size: Int): Boolean
    fun setBanner(text: String): Boolean
    /** Test-only: launch the visible GraphicsActivity for a built graphics project. */
    fun startVisibleGraphics(project: String): Boolean = false
    /** Test-only: hold/release a screen wake lock for clean automated M5 runs. */
    fun keepScreen(on: Boolean): Boolean = false
    /** Test-only: simulate user input/noise for clean:false benchmark checks. */
    fun benchmarkNoise(count: Int = 1): Boolean = false
    /** Test-only: deliver a safe TRIM_MEMORY_RUNNING_LOW callback for M6 low-memory checks. */
    fun trimMemory(): Boolean = false
}

class McpTestFixtureImpl(
    private val context: Context,
    private val projectsDir: () -> File,
    private val busy: ProjectBusyRegistry,
    private val startVisible: ((String) -> Boolean)? = null,
) : McpTestFixture {
    constructor(
        context: Context,
        projectsDir: File,
        busy: ProjectBusyRegistry,
        startVisible: ((String) -> Boolean)? = null,
    ) : this(context, { projectsDir }, busy, startVisible)

    private val handles = ConcurrentHashMap<String, ProjectBusyRegistry.Handle>()

    override fun busyAcquire(project: String, kind: String): Boolean {
        if (handles.containsKey(project)) return false
        val h = busy.acquire(project, kind) ?: return false
        handles[project] = h
        return true
    }

    override fun busyRelease(project: String): Boolean {
        val h = handles.remove(project) ?: return false
        busy.release(h)
        return true
    }

    override fun busyKind(project: String): String? = busy.kindOf(project)

    override fun setBanner(text: String): Boolean {
        UiProbe.setBanner(text)
        return true
    }

    override fun startVisibleGraphics(project: String): Boolean =
        startVisible?.invoke(project) ?: false

    override fun keepScreen(on: Boolean): Boolean = TestScreenWake.set(context, on)

    override fun benchmarkNoise(count: Int): Boolean {
        UserActivity.injectTestNoise(count)
        return true
    }

    override fun trimMemory(): Boolean {
        val app = context.applicationContext as? RustyApp ?: return false
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        return true
    }

    private fun targetFile(project: String, path: String): File? {
        val dir = File(projectsDir(), project)
        if (!dir.isDirectory) return null
        val rel = path.replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        val file = File(dir, rel)
        file.parentFile?.mkdirs()
        return file
    }

    override fun writeRaw(project: String, path: String, base64: String): Boolean {
        val file = targetFile(project, path) ?: return false
        return runCatching {
            file.writeBytes(Base64.getDecoder().decode(base64))
            true
        }.getOrDefault(false)
    }

    override fun writeSized(project: String, path: String, size: Int): Boolean {
        val file = targetFile(project, path) ?: return false
        if (size < 0 || size > 4 * 1024 * 1024) return false
        return runCatching {
            file.writeBytes(ByteArray(size) { 'x'.code.toByte() })
            true
        }.getOrDefault(false)
    }

    override fun createSymlink(project: String, path: String, target: String): Boolean {
        val dir = File(projectsDir(), project)
        if (!dir.isDirectory) return false
        val rel = path.replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            return false
        }
        val file = File(dir, rel)
        if (file.exists() || Files.isSymbolicLink(file.toPath())) return false
        file.parentFile?.mkdirs()
        return runCatching { Files.createSymbolicLink(file.toPath(), File(target).toPath()) }.isSuccess
    }
}

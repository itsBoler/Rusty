package org.rusty.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.diagnostics.AppDiagnostics
import org.rusty.app.mcp.McpJobManager
import org.rusty.app.mcp.McpM3Tools
import org.rusty.app.mcp.McpToolException
import org.rusty.app.mcp.McpTokenStore
import org.rusty.app.mcp.McpTools
import org.rusty.app.projects.ProjectManager

/** M3a emulator integration tests: real toolchain build/run/stop jobs + diagnostics. */
@RunWith(AndroidJUnit4::class)
class M3aIntegrationTest {
    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private lateinit var jobs: McpJobManager
    private val created = mutableListOf<String>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        jobs = domain.mcpJobs
    }

    @After
    fun tearDown() {
        for (name in created.reversed()) {
            val p = domain.projects.list().firstOrNull { it.name == name }
            if (p != null) runCatching { domain.projects.delete(p) }
        }
    }

    private fun toolchain() = TestToolchain.ensure(context)

    private fun create(name: String, main: String, template: ProjectManager.Template = ProjectManager.Template.TerminalHello, sdk: File? = null): ProjectManager.Project {
        val p = domain.projects.create(name, template, sdk)
        created += p.name
        domain.projects.writeFile(p, "src/main.rs", main)
        return p
    }

    private fun waitTerminal(jobId: String, timeoutMs: Long = 240_000): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: JSONObject? = null
        while (System.currentTimeMillis() < deadline) {
            last = jobs.getLogs(jobId, 0, 1000, "all")
            val status = last.getString("status")
            if (status in setOf("succeeded", "failed", "cancelled", "stopped")) return last
            Thread.sleep(100)
        }
        error("job $jobId timed out: ${last?.optString("status")}")
    }

    @Test
    fun buildRunStopAndBusyRegistry() {
        assumeTrue("toolchain unavailable", toolchain() != null)
        val name = "m3a_it_${System.currentTimeMillis()}"
        val p = create(name, "fn main() {\n    println!(\"M3A_IT_OK\");\n}\n")
        val build = jobs.startBuild(name)
        val bj = waitTerminal(build.getString("jobId"))
        assertEquals("succeeded", bj.getString("status"))
        assertTrue(bj.getJSONObject("build").getBoolean("success"))
        assertTrue(jobs.getLogs(build.getString("jobId"), 0, 2, "all").getJSONObject("logs").getInt("totalLines") > 0)

        val run = jobs.startRun(name)
        val rj = waitTerminal(run.getString("jobId"))
        assertEquals("succeeded", rj.getString("status"))
        assertEquals(0, rj.getJSONObject("run").getInt("exitCode"))
        val runLogs = jobs.getLogs(run.getString("jobId"), 0, 1000, "all")
        val texts = runLogs.getJSONObject("logs").getJSONArray("lines")
        assertTrue((0 until texts.length()).any { texts.getJSONObject(it).getString("text").contains("M3A_IT_OK") })

        // loop {} run: busy blocks delete/rename, stop ends it and releases busy.
        domain.projects.writeFile(p, "src/main.rs", "fn main() {\n    loop {}\n}\n")
        val loopJob = jobs.startRun(name)
        val id = loopJob.getString("jobId")
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline && domain.busy.kindOf(name) != "terminal") {
            Thread.sleep(100)
        }
        assertEquals("terminal", domain.busy.kindOf(name))
        val m2 = McpTools(domain.projects, domain.busy)
        val del = m2.callTool("delete_project", JSONObject().put("name", name))
        assertTrue(del.isError)
        assertEquals("project_busy", del.structured.getJSONObject("error").getString("code"))
        val stop = jobs.stop(id, null)
        assertEquals("stopped", stop.getString("status"))
        assertFalse(domain.busy.isBusy(name))
        assertEquals("stopped", waitTerminal(id, 10_000).getString("status"))
        assertTrue(m2.callTool("delete_project", JSONObject().put("name", name)).let { !it.isError })
        created.remove(name)
    }

    @Test
    fun diagnosticsToolsMatchHelpersAndAreTokenFree() {
        val tools = McpM3Tools(context, domain)
        val cache = tools.callTool("get_cache_status", JSONObject()).structured
        val screen = tools.callTool("get_diagnostics_screen", JSONObject()).structured
        assertEquals(cache.getString("cacheKeyDerived"), screen.getString("cacheKeyDerived"))
        assertEquals(cache.getString("cacheKeyStored"), screen.getString("cacheKeyStored"))
        assertEquals(cache.getLong("cacheSizeBytes"), screen.getLong("cacheSizeBytes"))
        assertEquals(cache.getBoolean("warmUpPending"), screen.getBoolean("warmUpPending"))
        assertTrue(cache.has("storageBreakdown"))
        assertTrue(screen.has("storageBreakdown"))
        assertTrue(cache.getJSONObject("storageBreakdown").has("projectTargets"))
        val direct = AppDiagnostics.cacheStatus(context)
        assertEquals(direct.getString("cacheKeyDerived"), cache.getString("cacheKeyDerived"))
        assertEquals(direct.getLong("cacheSizeBytes"), cache.getLong("cacheSizeBytes"))
        val settings = tools.callTool("get_settings", JSONObject()).structured
        assertTrue(settings.has("storageBreakdown"))
        val token = McpTokenStore.tokenFile(context)
        val tokenText = if (token.isFile) token.readText().trim() else ""
        assertFalse(tokenText.isNotEmpty() && settings.toString().contains(tokenText))
        assertTrue(tools.callTool("get_toolchain_info", JSONObject()).structured.has("installed"))
    }

    @Test
    fun addDependencyCfgIfOnWarmGraphicsCacheDoesNotRebuildWgpu() {
        val tc = toolchain()
        assumeTrue("toolchain unavailable", tc != null)
        assumeTrue("graphics cache not warm; skipping heavy build", TestToolchain.isWarm(context, tc!!))
        val sdk = File(tc.prefix, "sdk")
        val name = "m3a_gfx_it_${System.currentTimeMillis()}"
        create(name, "fn main() {}\n", ProjectManager.Template.GraphicsTriangle, sdk)
        val start = jobs.startAddDependency(name, "cfg-if", "1", emptyList())
        val final = waitTerminal(start.getString("jobId"), 300_000)
        assertEquals("succeeded", final.getString("status"))
        val crates = final.getJSONObject("build").getJSONArray("compiledCrates")
        val names = (0 until crates.length()).map { crates.getString(it) }
        assertFalse("wgpu/naga must not rebuild: $names", names.any { it.contains("wgpu") || it.contains("naga") })
        assertTrue(domain.projects.readFile(domain.projects.list().first { it.name == name }, "Cargo.toml").contains("cfg-if"))
    }
}

package org.rusty.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.rusty.app.mcp.McpM3bTools
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/** M3b emulator integration tests: real rust-analyzer diagnostics/completion/definition. */
@RunWith(AndroidJUnit4::class)
class M3bIntegrationTest {
    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private lateinit var tools: McpM3bTools
    private val created = mutableListOf<String>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        tools = McpM3bTools(context, domain)
    }

    @After
    fun tearDown() {
        domain.closeAnalyzer()
        for (name in created.reversed()) {
            domain.projects.list().firstOrNull { it.name == name }?.let { runCatching { domain.projects.delete(it) } }
        }
    }

    private fun toolchain(): ToolchainManager.Installed? {
        val tc = TestToolchain.ensure(context) ?: return null
        assumeTrue("installed toolchain lacks rust-analyzer/rust-src; reinstall the bundle", tc.hasAnalyzer)
        return tc
    }

    private fun createProject(name: String, main: String): ProjectManager.Project {
        val p = domain.projects.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        domain.projects.writeFile(p, "src/main.rs", main)
        return p
    }

    private fun call(name: String, args: JSONObject): JSONObject {
        val result = tools.callTool(name, args)
        assertFalse("tool $name failed: ${result.text}", result.isError)
        return result.structured
    }

    @Test
    fun analyzerToolsDiagnosticsCompletionDefinitionAndHeadless() {
        toolchain()
        val info = AppDiagnostics.toolchainInfo(context)
        assertTrue("rust-analyzer present", info.getBoolean("rustAnalyzerPresent"))
        assertTrue("rust-src present", info.getBoolean("rustSrcPresent"))
        val defs = tools.definitions().map { it.getString("name") }
        assertTrue(defs.containsAll(listOf("get_diagnostics", "complete", "goto_definition")))

        val name = "m3b_it_${System.currentTimeMillis()}"
        val p = createProject(
            name,
            "fn helper() -> u32 {\n    7\n}\n\nfn main() {\n    let value = 42;\n    let v = helper();\n    let _ = value;\n}\n",
        )
        val beforeUi = UiProbe.snapshotJson().toString()
        val clean = call("get_diagnostics", JSONObject().put("project", name))
        assertEquals(0, clean.getJSONObject("summary").getInt("total"))

        // Partial identifier completes to the local variable.
        domain.projects.writeFile(
            p,
            "src/main.rs",
            "fn helper() -> u32 {\n    7\n}\n\nfn main() {\n    let value = 42;\n    let v = helper();\n    let _ = val;\n}\n",
        )
        val comp = call(
            "complete",
            JSONObject().put("project", name).put("path", "src/main.rs").put("line", 8).put("column", 16),
        )
        val items = comp.getJSONArray("items")
        val labels = (0 until items.length()).map { items.getJSONObject(it).getString("label") }
        assertTrue("expected completion 'value' in $labels", labels.contains("value"))

        val defn = call(
            "goto_definition",
            JSONObject().put("project", name).put("path", "src/main.rs").put("line", 7).put("column", 15),
        )
        assertTrue("definition not found: $defn", defn.getBoolean("found"))
        val first = defn.getJSONArray("definitions").getJSONObject(0)
        assertEquals("src/main.rs", first.getString("file"))
        assertEquals(1, first.getInt("line"))
        assertEquals(4, first.getInt("column"))

        domain.projects.writeFile(
            p,
            "src/main.rs",
            "fn helper() -> u32 {\n    7\n}\n\nfn main() {\n    let value = 42;\n    let x: u32 = \"oops\";\n    let v = helper();\n    let _ = value;\n}\n",
        )
        val diag = call("get_diagnostics", JSONObject().put("project", name))
        val arr = diag.getJSONArray("diagnostics")
        assertTrue("expected E0308 diagnostic: $diag", arr.length() > 0)
        var found = false
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            if (d.optString("code") == "E0308" && d.optString("file") == "src/main.rs" &&
                d.optInt("line") == 7 && d.optInt("column") == 18
            ) {
                found = true
            }
        }
        assertTrue("E0308 at src/main.rs:7:18 not found: $diag", found)
        assertFalse(diag.toString().contains(context.filesDir.absolutePath))

        val escape = tools.callTool(
            "get_diagnostics",
            JSONObject().put("project", name).put("path", "../escape.rs"),
        )
        assertTrue(escape.isError)
        assertEquals("path_escape", escape.structured.getJSONObject("error").getString("code"))
        val badPos = tools.callTool(
            "complete",
            JSONObject().put("project", name).put("path", "src/main.rs").put("line", 99).put("column", 1),
        )
        assertTrue(badPos.isError)
        assertEquals("invalid_argument", badPos.structured.getJSONObject("error").getString("code"))

        assertEquals("analyzer calls must not disturb UI state", beforeUi, UiProbe.snapshotJson().toString())
    }
}

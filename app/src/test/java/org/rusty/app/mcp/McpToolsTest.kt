package org.rusty.app.mcp

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rusty.app.projects.ProjectBusyRegistry
import org.rusty.app.projects.ProjectManager

class McpToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var manager: ProjectManager
    private lateinit var busy: ProjectBusyRegistry
    private lateinit var tools: McpTools

    private fun setup(): McpTools {
        manager = ProjectManager(File(tmp.root, "projects"))
        busy = ProjectBusyRegistry()
        tools = McpTools(
            manager,
            busy,
            sdkDir = { File(tmp.root, "sdk").apply { mkdirs() } },
            guideText = { "# rusty-guide.md\nRead me first." },
        )
        return tools
    }

    private fun call(name: String, args: String): McpToolResult =
        tools.callTool(name, JSONObject(args))

    private fun ok(name: String, args: String): JSONObject {
        val r = call(name, args)
        assertFalse("expected ok but got ${r.text}", r.isError)
        return r.structured
    }

    private fun errCode(name: String, args: String): String {
        val r = call(name, args)
        assertTrue("expected error, got ${r.text}", r.isError)
        return r.structured.getJSONObject("error").getString("code")
    }

    private fun create(name: String = "p") {
        ok("create_project", """{"name":"$name","template":"terminal"}""")
    }

    private fun write(name: String, path: String, content: String) {
        ok("write_file", JSONObject().put("project", name).put("path", path).put("content", content).toString())
    }

    @Test
    fun projectToolsListCreateOpenDeleteAndShortNames() {
        setup()
        ok("create_project", """{"name":"g","template":"terminal"}""")
        ok("create_project", """{"name":"i","template":"terminal"}""")
        ok("create_project", """{"name":"o","template":"terminal"}""")
        assertEquals("project_exists", errCode("create_project", """{"name":"g","template":"terminal"}"""))
        val list = ok("list_projects", "{}").getJSONArray("projects")
        assertEquals(3, list.length())
        val open = ok("open_project", """{"name":"g"}""")
        assertEquals("terminal", open.getJSONObject("project").getString("kind"))
        assertEquals("project_not_found", errCode("open_project", """{"name":"missing"}"""))
        assertTrue(ok("delete_project", """{"name":"g"}""").getString("deleted") == "g")
        assertEquals(2, ok("list_projects", "{}").getJSONArray("projects").length())
        // Disk-vs-MCP: list_projects equals ProjectManager.list() after transitions.
        assertEquals(manager.list().map { it.name }.toSet(), (0 until 2).map {
            ok("list_projects", "{}").getJSONArray("projects").getJSONObject(it).getString("name")
        }.toSet())
    }

    @Test
    fun createGraphicsTemplateRequiresSdkAndKind() {
        setup()
        val r = ok("create_project", """{"name":"gfx","template":"graphics_triangle"}""")
        assertEquals("graphics", r.getJSONObject("project").getString("kind"))
        val scene = ok("create_project", """{"name":"scene","template":"graphics_3d"}""")
        assertEquals("graphics", scene.getJSONObject("project").getString("kind"))
        val sceneMain = File(manager.projectsDir, "scene/src/main.rs").readText()
        assertTrue(sceneMain.isNotBlank())
        assertEquals("invalid_argument", errCode("create_project", """{"name":"bad","template":"nope"}"""))
    }

    @Test
    fun importProjectFileMapRulesAndLayout() {
        setup()
        val files = JSONObject()
            .put("Cargo.toml", "[package]\nname = \"imp\"\nversion = \"0.1.0\"\nedition = \"2021\"\n")
            .put("src/main.rs", "fn main() { println!(\"hi\"); }\n")
            .put("notes.txt", "keep\n")
        val r = ok("import_project", JSONObject().put("name", "imp").put("files", files).toString())
        assertEquals("terminal", r.getJSONObject("project").getString("kind"))
        assertTrue(File(manager.projectsDir, "imp/src/lib.rs").isFile)
        assertEquals("project_exists", errCode("import_project", JSONObject().put("name", "imp").put("files", files).toString()))

        val missingMain = JSONObject().put("Cargo.toml", files.getString("Cargo.toml"))
        assertEquals("import_invalid", errCode("import_project", JSONObject().put("name", "m2").put("files", missingMain).toString()))

        val workspace = JSONObject()
            .put("Cargo.toml", "[workspace]\nmembers = [\"a\"]\n")
            .put("src/main.rs", "fn main() {}")
        assertEquals("import_invalid", errCode("import_project", JSONObject().put("name", "ws").put("files", workspace).toString()))

        val escapeDep = JSONObject()
            .put("Cargo.toml", "[package]\nname=\"x\"\n[dependencies]\nfoo = { path = \"../foo\" }\n")
            .put("src/main.rs", "fn main() {}")
        assertEquals("import_invalid", errCode("import_project", JSONObject().put("name", "dep").put("files", escapeDep).toString()))

        val gfxManifest = "[package]\nname=\"g\"\n[dependencies]\nrusty = { path = \"sdk/rusty\", features = [\"wgpu\"] }\n"
        val gfx = JSONObject().put("Cargo.toml", gfxManifest).put("src/main.rs", "fn main() {}")
        val gr = ok("import_project", JSONObject().put("name", "gfx").put("files", gfx).toString())
        assertEquals("graphics", gr.getJSONObject("project").getString("kind"))
        assertTrue(File(manager.projectsDir, "gfx/src/lib.rs").readText().contains("rusty_graphics_program"))

        val traversal = JSONObject(files.toString()).put("../evil.rs", "x")
        assertEquals("path_escape", errCode("import_project", JSONObject().put("name", "evil").put("files", traversal).toString()))
        val absolute = JSONObject(files.toString()).put("/tmp/evil.rs", "x")
        assertEquals("path_escape", errCode("import_project", JSONObject().put("name", "evil2").put("files", absolute).toString()))
        assertFalse(File(manager.projectsDir, "evil").exists())
        assertFalse(File(manager.projectsDir, "evil2").exists())
    }

    @Test
    fun listProjectsMatchesDiskFixtureAndIgnoresNonProjectDirs() {
        setup()
        val p1 = File(manager.projectsDir, "diskproj").apply { mkdirs() }
        File(p1, "Cargo.toml").writeText("[package]\nname = \"diskproj\"\n")
        File(manager.projectsDir, "notaproject").mkdirs()
        val names = ok("list_projects", "{}").getJSONArray("projects")
            .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }.toSet() }
        assertEquals(setOf("diskproj"), names)
        assertEquals(manager.list().map { it.name }.toSet(), names)
    }

    @Test
    fun fileTreeReadWriteCreatePatchRenameDelete() {
        setup()
        create()
        ok("create_file", """{"project":"p","path":"src/util.rs"}""")
        write("p", "src/util.rs", "fn a() {}\nfn b() {}\nfn b() {}\n")
        val read = ok("read_file", """{"project":"p","path":"src/util.rs","offsetLine":2,"limitLines":1}""")
        assertEquals("fn b() {}\n", read.getString("content"))
        assertEquals(3, read.getInt("totalLines"))
        assertTrue(read.getBoolean("truncated"))

        assertEquals("no_match", errCode("patch_file", """{"project":"p","path":"src/util.rs","old":"zzz","new":"x"}"""))
        assertEquals("ambiguous_match", errCode("patch_file", """{"project":"p","path":"src/util.rs","old":"fn b() {}\n","new":"x"}"""))
        val patched = ok("patch_file", """{"project":"p","path":"src/util.rs","old":"fn a() {}","new":"fn c() {}"}""")
        assertEquals(1, patched.getInt("replacements"))
        assertEquals("fn c() {}\nfn b() {}\nfn b() {}\n", File(manager.projectsDir, "p/src/util.rs").readText())
        ok("patch_file", """{"project":"p","path":"src/util.rs","old":"fn b() {}\n","new":"fn d() {}\n","replaceAll":true}""")
        assertEquals("fn c() {}\nfn d() {}\nfn d() {}\n", File(manager.projectsDir, "p/src/util.rs").readText())

        ok("rename_file", """{"project":"p","from":"src/util.rs","to":"src/helper.rs"}""")
        assertTrue(File(manager.projectsDir, "p/src/helper.rs").isFile)
        assertEquals("protected_file", errCode("rename_file", """{"project":"p","from":"src/main.rs","to":"src/x.rs"}"""))
        assertEquals("protected_file", errCode("delete_file", """{"project":"p","path":"src/main.rs"}"""))
        ok("delete_file", """{"project":"p","path":"src/helper.rs"}""")
        assertFalse(File(manager.projectsDir, "p/src/helper.rs").exists())

        val tree = ok("file_tree", """{"project":"p","offset":0,"limit":1}""")
        assertEquals(1, tree.getJSONArray("entries").length())
        assertTrue(tree.getBoolean("truncated"))
        assertTrue(tree.has("nextOffset"))
        // Read/write limits and UTF-8/binary checks.
        assertEquals("file_not_found", errCode("read_file", """{"project":"p","path":"src/nope.rs"}"""))
        assertEquals("file_exists", errCode("create_file", """{"project":"p","path":"src/main.rs"}"""))
        val big = "x".repeat(1024 * 1024 + 1)
        assertEquals("file_too_large", errCode("write_file", JSONObject().put("project", "p").put("path", "src/main.rs").put("content", big).toString()))
        File(manager.projectsDir, "p/src/bad.rs").writeBytes(byteArrayOf(0x66, 0x6f, 0x80.toByte()))
        assertEquals("invalid_utf8", errCode("read_file", """{"project":"p","path":"src/bad.rs"}"""))
        File(manager.projectsDir, "p/src/bin.rs").writeBytes(byteArrayOf(0, 1, 2))
        assertEquals("binary_file", errCode("read_file", """{"project":"p","path":"src/bin.rs"}"""))
    }

    @Test
    fun pathSafetyRejectsTraversalAbsoluteSymlinkAndNonEditable() {
        setup()
        create()
        val outside = File(tmp.root, "outside.rs").apply { writeText("secret") }
        assertEquals("path_escape", errCode("read_file", """{"project":"p","path":"../outside.rs"}"""))
        assertEquals("path_escape", errCode("read_file", """{"project":"p","path":"/data/x"}"""))
        assertEquals("not_editable", errCode("read_file", """{"project":"p","path":"src/lib.rs"}"""))
        assertEquals("not_editable", errCode("read_file", """{"project":"p","path":"Cargo.lock"}"""))
        val link = File(manager.projectsDir, "p/src/link.rs").toPath()
        val created = runCatching { Files.createSymbolicLink(link, outside.toPath()) }.isSuccess
        assumeTrue("symlinks not supported", created)
        assertEquals("symlink_not_allowed", errCode("read_file", """{"project":"p","path":"src/link.rs"}"""))
    }

    @Test
    fun busyProjectBlocksDeleteRenameButNotAfterRelease() {
        setup()
        create("p")
        ok("create_file", """{"project":"p","path":"src/other.rs"}""")
        val h = busy.acquire("p", "build")!!
        assertEquals("project_busy", errCode("delete_project", """{"name":"p"}"""))
        assertEquals("project_busy", errCode("delete_file", """{"project":"p","path":"src/other.rs"}"""))
        assertEquals("project_busy", errCode("rename_file", """{"project":"p","from":"src/other.rs","to":"src/x.rs"}"""))
        assertTrue(File(manager.projectsDir, "p/src/other.rs").isFile)
        busy.release(h)
        assertEquals("build", h.let { busy.acquire("p", "build")!!.let { "build" } })
        busy.clearAllForTest()
        // After release, both operations succeed.
        ok("delete_file", """{"project":"p","path":"src/other.rs"}""")
        ok("delete_project", """{"name":"p"}""")
        assertFalse(File(manager.projectsDir, "p").exists())
    }

    @Test
    fun toolDefinitionsContainAllProjectAndFileToolsWithoutConfirm() {
        setup()
        val names = tools.definitions().map { it.getString("name") }.toSet()
        assertTrue(
            names.containsAll(
                setOf(
                    "get_guide",
                    "list_projects", "create_project", "open_project", "import_project", "delete_project",
                    "file_tree", "read_file", "write_file", "patch_file", "create_file", "rename_file", "delete_file",
                ),
            ),
        )
        assertEquals(13, names.size)
        val deleteProject = tools.definitions().first { it.getString("name") == "delete_project" }
        assertFalse(deleteProject.getJSONObject("inputSchema").optJSONObject("properties")!!.has("confirm"))
    }

    @Test
    fun getGuideReturnsGuideAndNewProjectsHaveAgentsMd() {
        setup()
        val guide = ok("get_guide", "{}")
        assertEquals("markdown", guide.getString("format"))
        assertTrue(guide.getString("guide").contains("Read me first"))
        ok("create_project", """{"name":"ai_ready","template":"terminal"}""")
        val agents = File(manager.projectsDir, "ai_ready/AGENTS.md")
        assertTrue(agents.isFile)
        val text = agents.readText()
        assertTrue(text.contains("rusty-guide.md"))
        assertTrue(text.contains("get_guide"))
    }
}

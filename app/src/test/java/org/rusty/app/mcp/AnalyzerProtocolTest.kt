package org.rusty.app.mcp

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyzerProtocolTest {

    @Test
    fun framesAndReadsBackToBackMessages() {
        val a = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("result", JSONObject.NULL)
        val b = JSONObject().put("jsonrpc", "2.0").put("method", "x").put("params", JSONObject().put("text", "héllo"))
        val bytes = AnalyzerProtocol.frame(a) + AnalyzerProtocol.frame(b)
        val input = ByteArrayInputStream(bytes)
        val first = AnalyzerProtocol.readMessage(input)
        val second = AnalyzerProtocol.readMessage(input)
        assertEquals(1, first!!.getInt("id"))
        assertEquals("x", second!!.getString("method"))
        assertEquals("héllo", second.getJSONObject("params").getString("text"))
        assertNull(AnalyzerProtocol.readMessage(input))
    }

    @Test
    fun readMessageAcceptsLowercaseContentLengthAndLfOnly() {
        val body = "{\"jsonrpc\":\"2.0\",\"method\":\"m\"}"
        val frame = "content-length: ${body.toByteArray(StandardCharsets.UTF_8).size}\n\n$body"
        val msg = AnalyzerProtocol.readMessage(ByteArrayInputStream(frame.toByteArray()))
        assertEquals("m", msg!!.getString("method"))
    }

    @Test
    fun normalizesDiagnosticToProjectRelativeOneBased() {
        val d = JSONObject(
            """{"range":{"start":{"line":1,"character":17},"end":{"line":1,"character":23}},
                "severity":1,"code":"E0308","source":"rustc","message":"mismatched types"}""",
        )
        val out = AnalyzerProtocol.diagnosticJson(d, "src/main.rs")
        assertEquals("src/main.rs", out.getString("file"))
        assertEquals(2, out.getInt("line"))
        assertEquals(18, out.getInt("column"))
        assertEquals(2, out.getInt("endLine"))
        assertEquals(24, out.getInt("endColumn"))
        assertEquals("error", out.getString("severity"))
        assertEquals("E0308", out.getString("code"))
    }

    @Test
    fun mapsSeverityAndCompletionKinds() {
        assertEquals("warning", AnalyzerProtocol.severityName(2))
        assertEquals("info", AnalyzerProtocol.severityName(3))
        assertEquals("hint", AnalyzerProtocol.severityName(4))
        assertEquals("function", AnalyzerProtocol.completionKind(3))
        assertEquals("variable", AnalyzerProtocol.completionKind(6))
        assertEquals("keyword", AnalyzerProtocol.completionKind(14))
    }

    @Test
    fun normalizesLocationAndLocationLinkDefinitions() {
        val base = File("/tmp/proj")
        val tc = File("/tmp/toolchain")
        val array = JSONArray()
            .put(JSONObject("""{"uri":"file:///tmp/proj/src/main.rs","range":{"start":{"line":0,"character":3},"end":{"line":0,"character":9}}}"""))
            .put(JSONObject("""{"targetUri":"file:///tmp/toolchain/lib/rustlib/src/rust/library/core/src/lib.rs","targetSelectionRange":{"start":{"line":4,"character":0},"end":{"line":4,"character":3}}}"""))
        val out = AnalyzerProtocol.definitionsJson(array, base, tc)
        assertEquals(2, out.length())
        val first = out.getJSONObject(0)
        assertEquals("src/main.rs", first.getString("file"))
        assertEquals(1, first.getInt("line"))
        assertEquals(4, first.getInt("column"))
        assertEquals("<toolchain>/lib/rustlib/src/rust/library/core/src/lib.rs", out.getJSONObject(1).getString("file"))
    }

    @Test
    fun sanitizesAbsolutePathsInUris() {
        val base = File("/tmp/proj")
        val uri = "file:///data/user/0/org.rusty.app/files/projects/demo/src/main.rs"
        assertEquals("src/main.rs", AnalyzerProtocol.sanitizedFile(uri, File("/data/user/0/org.rusty.app/files/projects/demo"), null))
        assertEquals("<external>", AnalyzerProtocol.sanitizedFile(uri, base, null))
    }

    @Test
    fun shadowManifestRemovesOnlyLibAndAutobins() {
        val manifest = """
            [package]
            name = "demo"
            version = "0.1.0"
            edition = "2021"
            autobins = false

            [lib]
            crate-type = ["cdylib"]
            path = "src/lib.rs"

            [dependencies]
            foo = "1"

            [profile.dev]
            debug = "line-tables-only"
        """.trimIndent() + "\n"
        val out = AnalyzerShadow.manifestForAnalyzer(manifest)
        assertFalse(out.contains("[lib]"))
        assertFalse(out.contains("crate-type"))
        assertFalse(out.contains("autobins"))
        assertTrue(out.contains("name = \"demo\""))
        assertTrue(out.contains("[dependencies]\nfoo = \"1\""))
        assertTrue(out.contains("[profile.dev]"))
        assertNotNull(AnalyzerShadow.sourceFiles(listOf("Cargo.toml", "src/main.rs", "src/util.rs", "src/lib.rs")))
        assertEquals(listOf("src/main.rs", "src/util.rs"), AnalyzerShadow.sourceFiles(listOf("Cargo.toml", "src/main.rs", "src/util.rs", "src/lib.rs")))
    }
}

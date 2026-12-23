package org.rusty.app.mcp

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/** An analyzer failure with a stable tool error code. */
internal class AnalyzerException(val code: String, message: String) : Exception(message)

/** Pure LSP JSON-RPC framing and normalization helpers for the M3b analyzer tools. */
internal object AnalyzerProtocol {
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024
    private const val MAX_HEADER_LINE = 4096

    /** Encode one JSON-RPC message with an LSP Content-Length header. */
    fun frame(message: JSONObject): ByteArray {
        val body = message.toString().toByteArray(StandardCharsets.UTF_8)
        val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        val out = ByteArray(header.size + body.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(body, 0, out, header.size, body.size)
        return out
    }

    /**
     * Read one framed JSON-RPC message. Returns null on a clean EOF before any header byte.
     * Reads byte-for-byte instead of using BufferedReader so it never buffers past a frame.
     */
    fun readMessage(input: InputStream): JSONObject? {
        var contentLength = -1
        var sawAny = false
        while (true) {
            val line = readHeaderLine(input)
            if (line == null) {
                if (!sawAny) return null
                throw EOFException("Truncated LSP header")
            }
            sawAny = true
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                val name = line.substring(0, idx).trim().lowercase()
                if (name == "content-length") {
                    contentLength = line.substring(idx + 1).trim().toIntOrNull()
                        ?: throw IOException("Invalid Content-Length: $line")
                }
            }
        }
        if (contentLength <= 0 || contentLength > MAX_FRAME_BYTES) {
            throw IOException("Invalid LSP Content-Length: $contentLength")
        }
        val body = ByteArray(contentLength)
        var off = 0
        while (off < contentLength) {
            val n = input.read(body, off, contentLength - off)
            if (n < 0) throw EOFException("Truncated LSP body")
            off += n
        }
        return try {
            JSONObject(String(body, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw IOException("Invalid LSP JSON: ${e.message}")
        }
    }

    private fun readHeaderLine(input: InputStream): String? {
        val buf = ArrayList<Byte>(128)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.isEmpty()) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
            if (b == '\n'.code) {
                if (buf.isNotEmpty() && buf[buf.size - 1] == '\r'.code.toByte()) buf.removeAt(buf.size - 1)
                return String(buf.toByteArray(), StandardCharsets.US_ASCII)
            }
            buf.add(b.toByte())
            if (buf.size > MAX_HEADER_LINE) throw IOException("LSP header line too long")
        }
    }

    fun fileUri(file: File): String = file.toPath().toUri().toASCIIString()

    /** Project-relative path for a file URI inside [baseDir], or null. */
    fun relativeFile(uri: String, baseDir: File): String? {
        val file = fileFromUri(uri) ?: return null
        val base = runCatching { baseDir.canonicalFile }.getOrNull() ?: return null
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!canonical.toPath().startsWith(base.toPath())) return null
        return canonical.relativeTo(base).path.replace('\\', '/')
    }

    /** Sanitized display path for a file URI: project-relative, `<toolchain>/…` or `<external>`. */
    fun sanitizedFile(uri: String, baseDir: File, toolchainPrefix: File?): String {
        relativeFile(uri, baseDir)?.let { return it }
        val file = fileFromUri(uri) ?: return "<external>"
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return "<external>"
        if (toolchainPrefix != null) {
            val prefix = runCatching { toolchainPrefix.canonicalFile }.getOrNull()
            if (prefix != null && canonical.toPath().startsWith(prefix.toPath())) {
                return "<toolchain>/" + canonical.relativeTo(prefix).path.replace('\\', '/')
            }
        }
        return "<external>"
    }

    private fun fileFromUri(uri: String): File? = runCatching {
        val parsed = URI(uri)
        if (parsed.scheme != "file") return null
        File(parsed)
    }.getOrNull()

    /** 1-based (line, column) → 0-based LSP position. */
    fun lspPosition(line: Int, column: Int): Pair<Int, Int> = (line - 1) to (column - 1)

    private fun lsp(line: Int, character: Int): Pair<Int, Int> =
        (line.coerceAtLeast(0) + 1) to (character.coerceAtLeast(0) + 1)

    fun severityName(severity: Int): String = when (severity) {
        1 -> "error"
        2 -> "warning"
        3 -> "info"
        4 -> "hint"
        else -> "error"
    }

    fun completionKind(code: Int): String = when (code) {
        1 -> "text"
        2 -> "method"
        3 -> "function"
        4 -> "constructor"
        5 -> "field"
        6 -> "variable"
        7 -> "class"
        8 -> "interface"
        9 -> "module"
        10 -> "property"
        11 -> "unit"
        12 -> "value"
        13 -> "enum"
        14 -> "keyword"
        15 -> "snippet"
        16 -> "color"
        17 -> "file"
        18 -> "reference"
        19 -> "folder"
        20 -> "enum_member"
        21 -> "constant"
        22 -> "struct"
        23 -> "event"
        24 -> "operator"
        25 -> "type_parameter"
        else -> "unknown"
    }

    /** Normalize an LSP Diagnostic into the M3b result shape (1-based line/column). */
    fun diagnosticJson(diagnostic: JSONObject, fileRel: String): JSONObject {
        val range = diagnostic.optJSONObject("range") ?: JSONObject()
        val start = range.optJSONObject("start") ?: JSONObject()
        val end = range.optJSONObject("end") ?: JSONObject()
        val (line, column) = lsp(start.optInt("line", 0), start.optInt("character", 0))
        val (endLine, endColumn) = lsp(end.optInt("line", 0), end.optInt("character", 0))
        val codeObj = diagnostic.opt("code")
        val code: Any = when (codeObj) {
            is String -> codeObj
            is Number -> codeObj.toString()
            else -> JSONObject.NULL
        }
        val source = diagnostic.optString("source").ifEmpty { "rust-analyzer" }
        return JSONObject()
            .put("file", fileRel)
            .put("line", line)
            .put("column", column)
            .put("endLine", endLine)
            .put("endColumn", endColumn)
            .put("severity", severityName(diagnostic.optInt("severity", 1)))
            .put("code", code)
            .put("source", source)
            .put("message", diagnostic.optString("message").take(4000))
    }

    /** Normalize one LSP CompletionItem, bounded and free of file paths. */
    fun completionItemJson(item: JSONObject): JSONObject {
        val out = JSONObject()
            .put("label", item.optString("label"))
        val kindCode = item.optInt("kind", 0)
        if (kindCode > 0) {
            out.put("kind", completionKind(kindCode))
            out.put("kindCode", kindCode)
        }
        val detail = item.optString("detail")
        if (detail.isNotEmpty()) out.put("detail", detail.take(500))
        when (val doc = item.opt("documentation")) {
            is String -> if (doc.isNotEmpty()) out.put("documentation", doc.take(1000))
            is JSONObject -> doc.optString("value").takeIf { it.isNotEmpty() }?.let {
                out.put("documentation", it.take(1000))
            }
        }
        val insert = item.optString("insertText")
        if (insert.isNotEmpty()) out.put("insertText", insert.take(500))
        val sort = item.optString("sortText")
        if (sort.isNotEmpty()) out.put("sortText", sort.take(100))
        return out
    }

    /**
     * Normalize `textDocument/definition` result (Location, Location[], LocationLink[])
     * into definitions with sanitized file paths and 1-based positions.
     */
    fun definitionsJson(result: Any?, baseDir: File, toolchainPrefix: File?): JSONArray {
        val out = JSONArray()
        val items = when (result) {
            is JSONArray -> (0 until result.length()).mapNotNull { result.optJSONObject(it) }
            is JSONObject -> listOf(result)
            else -> emptyList()
        }
        for (item in items.take(20)) {
            val uri = item.optString("uri").ifEmpty { item.optString("targetUri") }
            if (uri.isEmpty()) continue
            val range = item.optJSONObject("range")
                ?: item.optJSONObject("targetSelectionRange")
                ?: item.optJSONObject("targetRange")
                ?: continue
            val start = range.optJSONObject("start") ?: JSONObject()
            val end = range.optJSONObject("end") ?: JSONObject()
            val (line, column) = lsp(start.optInt("line", 0), start.optInt("character", 0))
            val (endLine, endColumn) = lsp(end.optInt("line", 0), end.optInt("character", 0))
            out.put(
                JSONObject()
                    .put("file", sanitizedFile(uri, baseDir, toolchainPrefix))
                    .put("line", line)
                    .put("column", column)
                    .put("endLine", endLine)
                    .put("endColumn", endColumn),
            )
        }
        return out
    }
}

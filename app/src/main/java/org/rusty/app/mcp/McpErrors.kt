package org.rusty.app.mcp

import org.json.JSONObject

/**
 * M6 error-message pass: every tool failure keeps its machine-readable code and specific
 * message, and adds an actionable hint. Never includes the token or app-private paths.
 */
object McpErrors {
    private const val FALLBACK = "Check the tool inputSchema with tools/list and correct the input before retrying."

    fun hintFor(code: String): String = when (code) {
        "invalid_argument" -> "Check the tool inputSchema in tools/list and correct the named argument/range."
        "unknown_tool" -> "Call tools/list to see available tools."
        "internal_error" -> "Retry once; if it persists, check the MCP status screen / Diagnostics for details."
        "project_not_found" -> "Call list_projects to see valid project names."
        "project_exists" -> "Choose another project name or open/delete the existing project."
        "project_busy" -> "Wait for the active job to finish or call stop, then retry."
        "toolchain_not_installed" -> "Install the Rust toolchain in Rusty Settings, then retry."
        "analyzer_unavailable" -> "Reinstall the toolchain bundle in Rusty Settings (it must include rust-analyzer and rust-src), then retry."
        "analyzer_failed" -> "Retry; if it repeats, check get_toolchain_info and reinstall the toolchain bundle."
        "analyzer_timeout" -> "Increase timeoutMs or retry after rust-analyzer warms up; check get_diagnostics with a larger timeout."
        "build_required" -> "Call build for this graphics project first, then retry."
        "project_not_graphics" -> "Use a graphics project (see list_projects kind=graphics)."
        "size_too_large" -> "Reduce width/height so width*height is at most 4194304 pixels."
        "screenshot_too_large" -> "Reduce width/height; the PNG must be at most 8 MiB."
        "gfx_timeout" -> "The graphics program produced no frame in time; check that it uses rusty::gfx::run_wgpu and renders a frame."
        "gfx_unavailable" -> "Retry; if it persists, check get_gfx_status and ensure Rusty is healthy."
        "gfx_init_failed" -> "Check the graphics program's initialization and wgpu errors in get_gfx_status."
        "gfxshot_busy" -> "Wait for the other headless graphics operation to finish, then retry."
        "stats_unavailable" -> "Ensure the program uses rusty::gfx::run_wgpu (the SDK stats loop) and renders frames."
        "no_frame" -> "Make the graphics program render at least one frame before timeoutMs."
        "program_panicked" -> "Fix the panic in the program (see the outcome message for file:line), then rebuild and retry."
        "program_crashed" -> "Fix the crash in the program (see the crash reason), then rebuild and retry; the main app is still alive."
        "file_not_found" -> "Check the project-relative path with file_tree, then retry."
        "path_escape" -> "Use a project-relative path without '..' or a leading slash."
        "invalid_path" -> "Use a non-empty project-relative path without NUL/empty components."
        "not_editable" -> "Only Cargo.toml and src/*.rs (except src/lib.rs) are editable."
        "protected_file" -> "Cargo.toml, src/main.rs and src/lib.rs are protected; edit src/main.rs with write_file instead."
        "file_exists" -> "Choose a new path or edit/delete the existing file first."
        "file_too_large" -> "Keep editable files at most 1 MiB or split the content."
        "binary_file" -> "Use UTF-8 text files only (NUL bytes are not supported)."
        "invalid_utf8" -> "Save the file as valid UTF-8 text."
        "no_match" -> "Read the current file and provide exact text that exists; check line endings."
        "ambiguous_match" -> "Provide more surrounding context to make the match unique or set replaceAll=true."
        "write_failed" -> "Check free storage space and the project-relative path, then retry."
        "not_a_file" -> "Point to a regular editable file, not a directory."
        "symlink_not_allowed" -> "Use a regular project file; symlinks are rejected for path safety."
        "dependency_exists" -> "Check Cargo.toml; this dependency is already declared."
        "import_invalid" -> "Provide a valid project file map with Cargo.toml and src/main.rs (no path escapes/workspaces)."
        "job_not_found" -> "Use a jobId returned by build/run/add_dependency/warm_up/clear_build_cache/run_benchmark."
        "no_active_job" -> "Pass jobId or check list_projects; there is no active MCP job for that project."
        "benchmark_not_run" -> "Call run_benchmark for this id first, or call get_benchmark_result with a jobId."
        "unknown_job_kind" -> "This job kind is not supported by this build."
        else -> FALLBACK
    }

    fun errorJson(code: String, message: String, details: JSONObject? = null): JSONObject {
        val err = JSONObject()
            .put("code", code)
            .put("message", message)
            .put("hint", hintFor(code))
        details?.let { err.put("details", it) }
        return err
    }

    fun result(e: McpToolException): McpToolResult {
        val message = e.message ?: e.code
        val structured = JSONObject().put("error", errorJson(e.code, message, e.details))
        return McpToolResult("$message (hint: ${hintFor(e.code)})", structured, isError = true)
    }
}

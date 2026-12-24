# Rusty MCP error catalog (M6 error-message pass)

Every tool failure returns `structuredContent.error` with:
- `code`: stable machine-readable code,
- `message`: specific human description,
- `hint`: actionable next step (also appended to the text content as `(hint: …)`),
- `details` (optional): small machine-readable context.

No error contains the MCP token or absolute app-private paths. HTTP/JSON-RPC errors use
status-specific messages (401 mentions `RUSTY_MCP_TOKEN` and restarting OpenCode; 403
mentions localhost Host/Origin; 404 mentions `POST /mcp` or re-running `initialize`; 405
mentions `POST /mcp`; unknown methods list supported methods; unknown tools mention
`tools/list`).

| Code | Meaning | Action (hint) |
|---|---|---|
| `invalid_argument` | Missing/invalid/out-of-range argument | Check the tool inputSchema in `tools/list` and correct the named argument/range. |
| `unknown_tool` | Tool name is not registered | Call `tools/list` to see available tools. |
| `internal_error` | Unexpected server failure | Retry once; if it persists, check MCP status / Diagnostics. |
| `project_not_found` | Project name does not exist | Call `list_projects` for valid names. |
| `project_exists` | Project name already exists | Choose another name or open/delete the existing project. |
| `project_busy` | Project/cache held by an active job | Wait for it to finish or call `stop`, then retry. |
| `toolchain_not_installed` | Rust toolchain missing | Install it in Rusty Settings, then retry. |
| `analyzer_unavailable` | rust-analyzer/session unavailable | Reinstall the toolchain bundle (rust-analyzer + rust-src) and retry. |
| `analyzer_failed` | Analyzer process/protocol failure | Retry; check `get_toolchain_info`, reinstall bundle if repeated. |
| `analyzer_timeout` | Analyzer request timed out | Increase `timeoutMs` or retry after warm-up. |
| `build_required` | Graphics project not built or sources changed | Call `build` first, then retry. |
| `project_not_graphics` | Graphics tool used on terminal project | Use a graphics project (`list_projects` kind=graphics). |
| `size_too_large` | Screenshot/frame-stats dimensions exceed 4 MP | Reduce width/height so width*height <= 4194304. |
| `screenshot_too_large` | PNG exceeds 8 MiB | Reduce width/height. |
| `gfx_timeout` | No frame within timeout | Check the program uses `rusty::gfx::run_wgpu` and renders. |
| `gfx_unavailable` | Headless service didn't connect | Retry; check `get_gfx_status`. |
| `gfx_init_failed` | wgpu/host init failed | Check graphics program initialization and `get_gfx_status`. |
| `gfxshot_busy` | Another headless graphics operation active | Wait for it to finish, then retry. |
| `stats_unavailable` | Frame stats not produced | Use the SDK `run_wgpu` loop and render frames. |
| `no_frame` | Program produced no frame | Render a frame before timeoutMs. |
| `program_panicked` | User program panicked | Fix panic (outcome has file:line), rebuild, retry; main app alive. |
| `program_crashed` | User program crashed (SIGSEGV etc.) | Fix crash, rebuild, retry; main app/`:gfx` isolated. |
| `file_not_found` | Project-relative file missing | Check `file_tree`, retry with existing path. |
| `path_escape` | `..`/absolute/unsafe path | Use project-relative path without `..` or leading `/`. |
| `invalid_path` | Empty/NUL/empty path component | Use a valid project-relative path. |
| `not_editable` | Protected/generated path | Only `Cargo.toml` and `src/*.rs` except `src/lib.rs` are editable. |
| `protected_file` | Rename/delete on protected file | `Cargo.toml`, `src/main.rs`, `src/lib.rs` are protected; edit main.rs with `write_file`. |
| `file_exists` | Create/rename target exists | Choose a new path or edit/delete existing file. |
| `file_too_large` | File/content > 1 MiB | Keep <= 1 MiB or split content. |
| `binary_file` | NUL/binary content | Use UTF-8 text files only. |
| `invalid_utf8` | File is not valid UTF-8 | Save as valid UTF-8 text. |
| `no_match` | `patch_file` old text not found | Read current file; provide exact existing text/line endings. |
| `ambiguous_match` | `patch_file` old text occurs multiple times | Add context or set `replaceAll=true`. |
| `write_failed` | Filesystem write/rename/delete failed | Check free space and path, then retry. |
| `not_a_file` | Path is a directory/non-file | Point to a regular editable file. |
| `symlink_not_allowed` | Path traverses/hits a symlink | Use a regular project file. |
| `dependency_exists` | Dependency already in Cargo.toml | Check Cargo.toml before adding. |
| `import_invalid` | Invalid imported project/file map | Provide Cargo.toml + src/main.rs, no escapes/workspaces. |
| `job_not_found` | Job id unknown/expired | Use a jobId returned by build/run/add_dependency/warm_up/clear_build_cache/run_benchmark. |
| `no_active_job` | No active MCP job for project | Pass jobId or check `list_projects`. |
| `benchmark_not_run` | No persisted result for benchmark id | Call `run_benchmark` first or pass a jobId. |
| `unknown_job_kind` | Unsupported kind | This build does not support that job kind. |
| (any future code) | Unknown error code | Fallback hint: check tool inputSchema in `tools/list` and correct input. |

M6-05 tests representative tool errors and HTTP/JSON-RPC errors on device and asserts
code/message/hint shape plus actionable guidance and no token/app-private path leakage.

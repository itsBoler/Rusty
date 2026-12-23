package org.rusty.app.mcp

/** Pure project-shadow helpers for the M3b analyzer. */
internal object AnalyzerShadow {
    /**
     * Build the Cargo.toml used in the analyzer shadow project: the project's manifest with
     * `autobins = false` and the `[lib]` cdylib wrapper removed, so `src/main.rs` is analyzed
     * as a normal binary crate root (rust-analyzer local completions work), while keeping
     * dependencies and profile settings.
     */
    fun manifestForAnalyzer(original: String): String {
        val out = StringBuilder()
        var inLib = false
        for (raw in original.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inLib = trimmed == "[lib]"
                if (inLib) continue
            }
            if (inLib) continue
            if (trimmed.replace(" ", "").replace("\t", "") == "autobins=false") continue
            out.append(raw).append('\n')
        }
        return out.toString()
    }

    /** Editable source files copied into the analyzer shadow (Cargo.toml handled separately). */
    fun sourceFiles(editableFiles: List<String>): List<String> =
        editableFiles.filter { it.endsWith(".rs") && it.startsWith("src/") && it != "src/lib.rs" }.sorted()
}

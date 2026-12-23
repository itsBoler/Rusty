package org.rusty.app.projects

/** Pure, formatting-preserving Cargo.toml dependency insertion (unit-tested). */
object CargoToml {
    class Failure(val code: String, message: String) : Exception(message)

    private val NAME_RE = Regex("[A-Za-z_][A-Za-z0-9_-]*")
    private val VERSION_RE = Regex("[0-9A-Za-z.*=^~<>,+\\- ]+")
    private val FEATURE_RE = Regex("[A-Za-z0-9_/-]+")

    fun addDependency(
        toml: String,
        name: String,
        version: String = "*",
        features: List<String> = emptyList(),
    ): String {
        validateName(name)
        validateVersion(version)
        features.forEach { validateFeature(it) }
        if (hasDependency(toml, name)) {
            throw Failure("dependency_exists", "Dependency \"$name\" already exists in Cargo.toml")
        }
        val line = dependencyLine(name, version.trim(), features)
        val lines = toml.lines().toMutableList()
        // lines() drops the final empty line for trailing newlines; remember it.
        val hadTrailingNewline = toml.endsWith("\n")
        val headerIdx = lines.indexOfFirst { it.trim() == "[dependencies]" }
        if (headerIdx < 0) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add("[dependencies]")
            lines.add(line)
        } else {
            var insertAt = lines.size
            for (i in headerIdx + 1 until lines.size) {
                if (lines[i].trim().startsWith("[")) {
                    insertAt = i
                    break
                }
            }
            // Insert before trailing blank lines that separate this section from the next.
            while (insertAt > headerIdx + 1 && lines[insertAt - 1].isBlank()) insertAt--
            lines.add(insertAt, line)
        }
        val out = lines.joinToString("\n")
        return if (hadTrailingNewline || out.endsWith("\n")) out else out + "\n"
    }

    fun dependencyLine(name: String, version: String, features: List<String>): String {
        if (features.isEmpty()) return "$name = \"$version\""
        val feats = features.joinToString(", ") { "\"$it\"" }
        return "$name = { version = \"$version\", features = [$feats] }"
    }

    fun hasDependency(toml: String, name: String): Boolean {
        var section = ""
        for (raw in toml.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line
                if (line == "[dependencies.$name]") return true
                continue
            }
            if (section == "[dependencies]" && line.isNotEmpty() && !line.startsWith("#")) {
                val key = line.substringBefore('=').trim().trim('"', '\'')
                if (key == name) return true
            }
        }
        return false
    }

    fun validateName(name: String) {
        if (!NAME_RE.matches(name)) {
            throw Failure("invalid_argument", "Invalid dependency name: $name")
        }
    }

    fun validateVersion(version: String) {
        val v = version.trim()
        if (v.isEmpty() || !VERSION_RE.matches(v)) {
            throw Failure("invalid_argument", "Invalid dependency version: $version")
        }
    }

    fun validateFeature(feature: String) {
        if (!FEATURE_RE.matches(feature)) {
            throw Failure("invalid_argument", "Invalid dependency feature: $feature")
        }
    }
}

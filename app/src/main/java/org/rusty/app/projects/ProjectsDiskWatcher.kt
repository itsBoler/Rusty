package org.rusty.app.projects

import java.io.File

/**
 * Polls the projects directory cheaply and only asks [ProjectManager] to list projects
 * when the directory/recent file fingerprint changes. Stops doing IO when not polled
 * (callers skip polling while the Home screen is not resumed).
 */
class ProjectsDiskWatcher(private val manager: ProjectManager) {
    data class Update(
        val projects: List<ProjectManager.Project>,
        val recent: List<ProjectManager.Project>,
    )

    internal var listCalls: Int = 0
        private set

    private var lastFingerprint: String? = null

    fun poll(): Update? {
        val fingerprint = fingerprint()
        if (fingerprint == lastFingerprint) return null
        lastFingerprint = fingerprint
        listCalls++
        return Update(manager.list(), manager.recent())
    }

    private fun fingerprint(): String {
        val base = manager.projectsDir
        val dirs = base.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            ?.joinToString("|") { dir ->
                val cargo = File(dir, "Cargo.toml")
                "${dir.name}:${dir.lastModified()}:${if (cargo.isFile) cargo.lastModified() else -1}"
            }
            .orEmpty()
        val recent = manager.recentFile().let { f ->
            if (f.isFile) "${f.lastModified()}:${f.length()}" else "-"
        }
        return "$dirs#$recent"
    }
}

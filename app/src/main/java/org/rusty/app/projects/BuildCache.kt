package org.rusty.app.projects

import android.content.Context
import android.system.Os
import android.system.StructStat
import java.io.File
import org.rusty.app.RustyApp
import org.rusty.app.storage.StorageAccess

/**
 * Accounting and cleanup for every build output directory Rusty creates.
 *
 * Build artifacts live in several places:
 *  - `rusty/target`: shared SDK/graphics/warm-up cache
 *  - `rusty/standard-warm`: shared dependency snapshot for standard winit projects
 *  - `rusty/project-target/<hash>`: private target per standard / colliding-import project
 *  - `rusty/analyzer-target`: rust-analyzer target
 *  - `validation/target`: developer Phase 2.5 validation target
 *
 * Hard-linked seeded targets share inodes with the warm snapshot (and each other), so
 * sizes are sampled from allocated blocks and de-duplicated by (device, inode). That
 * makes the storage breakdown reflect physical phone usage instead of counting the same
 * dependency files once per project.
 */
object BuildCache {
    data class ProjectTargetUsage(
        val id: String,
        val projectName: String?,
        val projectPath: String?,
        val bytes: Long,
        val orphan: Boolean,
    )

    data class Breakdown(
        val sharedBytes: Long,
        val standardWarmBytes: Long,
        val projectTargetsBytes: Long,
        val analyzerBytes: Long,
        val validationTargetBytes: Long,
        val cargoHomeBytes: Long,
        val validationCargoBytes: Long,
        val projectTargets: List<ProjectTargetUsage>,
    ) {
        /** Every clearable build folder (Cargo registries are kept for offline builds). */
        val totalBytes: Long
            get() = sharedBytes + standardWarmBytes + projectTargetsBytes +
                analyzerBytes + validationTargetBytes

        val orphanTargets: List<ProjectTargetUsage> get() = projectTargets.filter { it.orphan }
    }

    data class OrphanCleanupResult(val deletedTargets: Int, val freedBytes: Long)

    private data class Inode(val dev: Long, val ino: Long)

    /** Allocates each physical inode to the first category that references it. */
    private class PhysicalSampler {
        private val seen = HashSet<Inode>()
        private var stat: StructStat? = null

        fun tree(dir: File): Long {
            if (!dir.exists()) return 0L
            return walk(dir)
        }

        private fun walk(file: File): Long {
            if (file.isDirectory) {
                var total = 0L
                file.listFiles()?.forEach { total += walk(it) }
                return total
            }
            return if (file.isFile) fileBytes(file) else 0L
        }

        private fun fileBytes(file: File): Long {
            return try {
                val st = stat ?: StructStat().also { stat = it }
                Os.lstat(file.absolutePath, st)
                val dev = st.st_dev
                val ino = st.st_ino
                if (ino != 0L && dev != 0L) {
                    if (!seen.add(Inode(dev, ino))) return 0L
                }
                val blocks = st.st_blocks
                if (blocks > 0L) blocks * 512L else st.st_size.coerceAtLeast(0L)
            } catch (_: Throwable) {
                // Host JVM unit tests do not implement android.system.Os.
                file.length().coerceAtLeast(0L)
            }
        }
    }

    fun sharedTargetDir(filesDir: File): File = File(filesDir, "rusty/target")
    fun standardWarmTempDir(filesDir: File): File = File(filesDir, "rusty/standard-warm.tmp")
    fun projectTargetsDir(filesDir: File): File = File(filesDir, "rusty/project-target")
    fun analyzerTargetDir(filesDir: File): File = File(filesDir, "rusty/analyzer-target")
    fun validationTargetDir(filesDir: File): File = File(filesDir, "validation/target")
    fun cargoHomeDir(filesDir: File): File = File(filesDir, "rusty/cargo")
    fun validationCargoDir(filesDir: File): File = File(filesDir, "validation/cargo")

    fun liveProjects(context: Context): List<ProjectManager.Project> {
        val app = context.applicationContext as? RustyApp
        if (app != null) {
            val manager = runCatching { app.domain.projects }.getOrNull()
            if (manager != null) return runCatching { manager.list() }.getOrDefault(emptyList())
        }
        val bases = buildList {
            add(File(context.filesDir, "projects"))
            runCatching {
                if (StorageAccess.hasPermission(context) && StorageAccess.canWrite(StorageAccess.externalRoot())) {
                    add(StorageAccess.externalRoot())
                }
            }
        }
        return bases.flatMap { base ->
            base.listFiles().orEmpty()
                .filter { it.isDirectory && File(it, "Cargo.toml").isFile }
                .map { ProjectManager.Project(it.name, it) }
        }
    }

    fun breakdown(context: Context): Breakdown =
        breakdown(context.filesDir, liveProjects(context))

    fun breakdown(
        filesDir: File,
        projects: List<ProjectManager.Project>,
    ): Breakdown {
        val sampler = PhysicalSampler()
        val shared = sampler.tree(sharedTargetDir(filesDir))
        val warm = sampler.tree(ProjectBuilder.standardWarmDir(filesDir)) +
            sampler.tree(standardWarmTempDir(filesDir))
        val analyzer = sampler.tree(analyzerTargetDir(filesDir))
        val validationTarget = sampler.tree(validationTargetDir(filesDir))

        val liveByTarget = HashMap<String, ProjectManager.Project>()
        for (project in projects) {
            val target = ProjectBuilder.privateTargetDir(filesDir, project) ?: continue
            liveByTarget[target.name] = project
        }
        val projectRoot = projectTargetsDir(filesDir)
        val usages = (projectRoot.listFiles().orEmpty())
            .filter { it.isDirectory }
            .sortedBy { it.name }
            .map { dir ->
                val project = liveByTarget[dir.name]
                ProjectTargetUsage(
                    id = dir.name,
                    projectName = project?.name,
                    projectPath = project?.dir?.absolutePath,
                    bytes = sampler.tree(dir),
                    orphan = project == null,
                )
            }
        val cargo = sampler.tree(cargoHomeDir(filesDir))
        val validationCargo = sampler.tree(validationCargoDir(filesDir))
        return Breakdown(
            sharedBytes = shared,
            standardWarmBytes = warm,
            projectTargetsBytes = usages.sumOf { it.bytes },
            analyzerBytes = analyzer,
            validationTargetBytes = validationTarget,
            cargoHomeBytes = cargo,
            validationCargoBytes = validationCargo,
            projectTargets = usages,
        )
    }

    fun cacheSizeBytes(context: Context): Long = breakdown(context).totalBytes

    fun cacheSizeBytes(filesDir: File, projects: List<ProjectManager.Project>): Long =
        breakdown(filesDir, projects).totalBytes

    /** Remove private target dirs whose project no longer exists (or was renamed). */
    @Synchronized
    fun cleanOrphanProjectTargets(
        filesDir: File,
        projects: List<ProjectManager.Project>,
    ): OrphanCleanupResult {
        val root = projectTargetsDir(filesDir)
        if (!root.isDirectory) return OrphanCleanupResult(0, 0L)
        val live = projects.mapNotNull { ProjectBuilder.privateTargetDir(filesDir, it)?.name }.toSet()
        val sampler = PhysicalSampler()
        var deleted = 0
        var freed = 0L
        for (child in root.listFiles().orEmpty()) {
            if (!child.isDirectory || child.name in live) continue
            val bytes = sampler.tree(child)
            if (child.deleteRecursively()) {
                deleted++
                freed += bytes
            }
        }
        return OrphanCleanupResult(deleted, freed)
    }

    fun cleanOrphanProjectTargets(context: Context): OrphanCleanupResult =
        cleanOrphanProjectTargets(context.filesDir, liveProjects(context))

    /** Delete every clearable build folder. Cargo registries are preserved for offline builds. */
    @Synchronized
    fun clearAll(filesDir: File): Int {
        val dirs = listOf(
            sharedTargetDir(filesDir),
            ProjectBuilder.standardWarmDir(filesDir),
            standardWarmTempDir(filesDir),
            projectTargetsDir(filesDir),
            analyzerTargetDir(filesDir),
            validationTargetDir(filesDir),
        )
        var deleted = 0
        for (dir in dirs) {
            if (dir.exists()) {
                if (dir.deleteRecursively()) deleted++
                else if (dir.isDirectory) {
                    // Best-effort: remove remaining children even if a root delete failed.
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                    dir.deleteRecursively()
                }
            }
        }
        return deleted
    }

    fun clearAll(context: Context): Int = clearAll(context.filesDir)

    /** Delete a project's private target dir (never the shared graphics cache). */
    fun deleteProjectTarget(filesDir: File, project: ProjectManager.Project): Boolean {
        val target = ProjectBuilder.privateTargetDir(filesDir, project) ?: return false
        if (!target.exists()) return false
        return target.deleteRecursively()
    }

    fun standardWorkDir(filesDir: File, project: ProjectManager.Project): File =
        File(filesDir, "rusty/standard/${ProjectManager.sanitize(project.name)}")

    fun deleteProjectWorkDir(filesDir: File, project: ProjectManager.Project): Boolean {
        val dir = standardWorkDir(filesDir, project)
        return dir.exists() && dir.deleteRecursively()
    }
}

package org.rusty.app.projects

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory busy state shared by the UI runner and MCP tools (same main process).
 * Process death/restart always clears it. Every acquire must be released on every
 * failure path; handles are token-checked so an old job cannot release a newer one.
 */
class ProjectBusyRegistry {
    data class Handle(val project: String, val id: Long)
    private data class Entry(val id: Long, val kind: String)

    private val active = ConcurrentHashMap<String, Entry>()
    private val ids = AtomicLong(0)

    /** Returns null if the project is already busy. */
    fun acquire(project: String, kind: String): Handle? {
        val id = ids.incrementAndGet()
        return if (active.putIfAbsent(project, Entry(id, kind)) == null) {
            Handle(project, id)
        } else {
            null
        }
    }

    /** Change the kind of the current job (e.g. build -> terminal/graphics). */
    fun setKind(handle: Handle, kind: String) {
        active.computeIfPresent(handle.project) { _, current ->
            if (current.id == handle.id) Entry(current.id, kind) else current
        }
    }

    fun release(handle: Handle) {
        active.computeIfPresent(handle.project) { _, current ->
            if (current.id == handle.id) null else current
        }
    }

    /**
     * Run [block] while holding the project busy; always releases on return or throw
     * (simulates release on build failure / terminal abort / :gfx crash paths).
     */
    fun <T> withBusy(project: String, kind: String, block: (Handle) -> T): T {
        val handle = acquire(project, kind)
            ?: throw IllegalStateException("project_busy: $project (${kindOf(project) ?: "active"})")
        try {
            return block(handle)
        } finally {
            release(handle)
        }
    }

    fun kindOf(project: String): String? = active[project]?.kind

    fun isBusy(project: String): Boolean = active.containsKey(project)

    /** Snapshot of active busy keys (used by M5 benchmark clean checks). */
    fun keys(): Set<String> = active.keys.toSet()

    /** Used only by deterministic test fixtures/tests; never called by production paths. */
    fun clearAllForTest() {
        active.clear()
    }
}

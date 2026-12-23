package org.rusty.app.mcp

import org.json.JSONArray
import org.json.JSONObject

enum class McpJobStatus(val wire: String) {
    QUEUED("queued"),
    RUNNING("running"),
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    STOPPED("stopped");

    val terminal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == CANCELLED || this == STOPPED
}

data class McpJobLogLine(val seq: Int, val stream: String, val text: String)

data class McpJobBuildSummary(
    val success: Boolean,
    val compiled: Int = 0,
    val fresh: Int = 0,
    val compiledCrates: List<String> = emptyList(),
    val cargoMs: Long = 0,
    val exitCode: Int? = null,
    val diagnostics: List<JSONObject> = emptyList(),
)

data class McpJobRunSummary(
    val exitCode: Int?,
    val outcome: String,
    val durationMs: Long,
)

data class McpJobError(val code: String, val message: String)

/**
 * Pure JVM job records/logs for M3a. All mutations are synchronized; tool handlers only
 * see JSON snapshots. Logs are bounded by lines; pagination offsets are relative to the
 * retained buffer (seq numbers remain stable).
 */
class McpJobStore(
    private val maxJobs: Int = 50,
    private val maxLogLines: Int = 10_000,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    class Job internal constructor(
        val id: String,
        val kind: String,
        val project: String?,
        val createdAtMs: Long,
    ) {
        @Volatile
        var status: McpJobStatus = McpJobStatus.QUEUED
        var startedAtMs: Long? = null
        var finishedAtMs: Long? = null
        var build: McpJobBuildSummary? = null
        var run: McpJobRunSummary? = null
        var error: McpJobError? = null
        var result: JSONObject? = null
        val lines = ArrayList<McpJobLogLine>()
        private var nextSeq = 1

        fun appendLine(stream: String, text: String) {
            lines.add(McpJobLogLine(nextSeq++, stream, text))
        }

        fun durationMs(now: Long): Long? {
            val start = startedAtMs ?: return null
            val end = finishedAtMs ?: now
            return (end - start).coerceAtLeast(0)
        }
    }

    private val jobs = LinkedHashMap<String, Job>()
    private var nextJobId = 1

    @Synchronized
    fun create(kind: String, project: String?): Job {
        val id = "job-${nextJobId++}"
        val job = Job(id, kind, project, clock())
        jobs[id] = job
        if (jobs.size > maxJobs) {
            val victim = jobs.values.firstOrNull { it.status.terminal } ?: jobs.values.firstOrNull()
            if (victim != null && victim.id != id) jobs.remove(victim.id)
        }
        return job
    }

    @Synchronized
    fun get(id: String): Job? = jobs[id]

    @Synchronized
    fun setResult(id: String, value: JSONObject) {
        jobs[id]?.result = value
    }

    @Synchronized
    fun activeJobs(): List<Job> = jobs.values.filter { !it.status.terminal }

    @Synchronized
    fun activeForProject(project: String): Job? =
        jobs.values.lastOrNull { !it.status.terminal && it.project == project }

    @Synchronized
    fun activeGlobal(): Job? =
        jobs.values.lastOrNull { !it.status.terminal && it.project == null }

    @Synchronized
    fun all(): List<Job> = jobs.values.toList()

    @Synchronized
    fun markRunning(id: String) {
        val job = jobs[id] ?: return
        if (job.status == McpJobStatus.QUEUED) {
            job.status = McpJobStatus.RUNNING
            job.startedAtMs = clock()
        }
    }

    @Synchronized
    fun markTerminal(
        id: String,
        status: McpJobStatus,
        build: McpJobBuildSummary? = null,
        run: McpJobRunSummary? = null,
        error: McpJobError? = null,
        result: JSONObject? = null,
    ) {
        val job = jobs[id] ?: return
        job.status = status
        if (job.startedAtMs == null) job.startedAtMs = clock()
        job.finishedAtMs = clock()
        if (build != null) job.build = build
        if (run != null) job.run = run
        if (error != null) job.error = error
        if (result != null) job.result = result
    }

    @Synchronized
    fun appendLine(id: String, stream: String, text: String) {
        val job = jobs[id] ?: return
        job.appendLine(stream, text)
        while (job.lines.size > maxLogLines) job.lines.removeAt(0)
    }

    @Synchronized
    fun snapshotJson(
        id: String,
        offset: Int = 0,
        limit: Int = 200,
        stream: String = "all",
    ): JSONObject? {
        val job = jobs[id] ?: return null
        val now = clock()
        val filtered = if (stream == "all") {
            job.lines
        } else {
            job.lines.filter { it.stream == stream }
        }
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 1000)
        val total = filtered.size
        val end = minOf(total, safeOffset + safeLimit)
        val page = if (safeOffset < total) filtered.subList(safeOffset, end) else emptyList()
        val truncated = end < total
        val lineArray = JSONArray()
        page.forEach { line ->
            lineArray.put(
                JSONObject()
                    .put("seq", line.seq)
                    .put("stream", line.stream)
                    .put("text", line.text),
            )
        }
        val logs = JSONObject()
            .put("offset", safeOffset)
            .put("limit", safeLimit)
            .put("totalLines", total)
            .put("lines", lineArray)
            .put("truncated", truncated)
        if (truncated) logs.put("nextOffset", end)

        val out = JSONObject()
            .put("jobId", job.id)
            .put("kind", job.kind)
            .put("project", job.project ?: JSONObject.NULL)
            .put("status", job.status.wire)
            .put("createdAtMs", job.createdAtMs)
            .put("startedAtMs", job.startedAtMs ?: JSONObject.NULL)
            .put("finishedAtMs", job.finishedAtMs ?: JSONObject.NULL)
            .put("durationMs", job.durationMs(now) ?: JSONObject.NULL)
        job.build?.let { b ->
            val diags = JSONArray()
            b.diagnostics.forEach { diags.put(it) }
            out.put(
                "build",
                JSONObject()
                    .put("success", b.success)
                    .put("compiled", b.compiled)
                    .put("fresh", b.fresh)
                    .put("compiledCrates", JSONArray(b.compiledCrates))
                    .put("cargoMs", b.cargoMs)
                    .put("exitCode", b.exitCode ?: JSONObject.NULL)
                    .put("diagnostics", diags),
            )
        }
        job.run?.let { r ->
            out.put(
                "run",
                JSONObject()
                    .put("exitCode", r.exitCode ?: JSONObject.NULL)
                    .put("outcome", r.outcome)
                    .put("durationMs", r.durationMs),
            )
        }
        job.error?.let { e ->
            out.put("error", JSONObject().put("code", e.code).put("message", e.message))
        }
        job.result?.let { extra ->
            val keys = extra.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (!out.has(k)) out.put(k, extra.get(k))
            }
        }
        out.put("logs", logs)
        return out
    }
}

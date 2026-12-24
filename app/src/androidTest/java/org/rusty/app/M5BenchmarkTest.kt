package org.rusty.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpJobManager
import org.rusty.app.mcp.McpM5Tools
import org.rusty.app.mcp.McpTestFixtureImpl

/** M5 emulator integration: benchmark list/validation, assisted 3.1, 3.6, noisy fixture, result lookup, cancel. */
@RunWith(AndroidJUnit4::class)
class M5BenchmarkTest {
    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private lateinit var jobs: McpJobManager
    private lateinit var tools: McpM5Tools

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        jobs = domain.mcpJobs
        tools = McpM5Tools(context, domain)
    }

    @After
    fun tearDown() {
        runCatching { jobs.cancelAll() }
    }

    private fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
        val result = tools.callTool(name, args)
        assertFalse("tool $name failed: ${result.text}", result.isError)
        return result.structured
    }

    private fun errorCode(name: String, args: JSONObject): String {
        val result = tools.callTool(name, args)
        assertTrue("expected error for $name $args", result.isError)
        return result.structured.getJSONObject("error").getString("code")
    }

    private fun waitJob(jobId: String, timeoutMs: Long = 60_000): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: JSONObject? = null
        while (System.currentTimeMillis() < deadline) {
            last = jobs.getLogs(jobId, 0, 1000, "all")
            val status = last.getString("status")
            if (status in setOf("succeeded", "failed", "cancelled", "stopped")) return last
            Thread.sleep(100)
        }
        error("job $jobId timed out: ${last?.optString("status")}")
    }

    private fun firstResult(job: JSONObject): JSONObject =
        job.getJSONObject("benchmark").getJSONArray("results").getJSONObject(0)

    @Test
    fun listValidationAndAssistedColdStart() {
        val names = tools.definitions().map { it.getString("name") }
        assertTrue(names.containsAll(listOf("list_benchmarks", "run_benchmark", "get_benchmark_result")))

        val listed = call("list_benchmarks")
        val arr = listed.getJSONArray("benchmarks")
        assertEquals(7, arr.length())
        val byId = (0 until arr.length()).associate { arr.getJSONObject(it).getString("id") to arr.getJSONObject(it) }
        assertEquals(setOf("3.1", "3.2", "3.3", "3.4", "3.5", "3.6", "3.7"), byId.keys)
        assertEquals("headless", byId.getValue("3.7").getString("mode"))
        assertEquals("visible", byId.getValue("3.6").getString("mode"))
        assertTrue(byId.getValue("3.1").getBoolean("assisted"))
        assertEquals(3, byId.getValue("3.4").getInt("defaultRepeats"))
        assertEquals(1, byId.getValue("3.2").getInt("defaultRepeats"))

        // Validation errors are clean invalid_argument / unknown.
        assertEquals(
            "invalid_argument",
            errorCode("run_benchmark", JSONObject().put("id", "3.5").put("suite", "fast")),
        )
        assertEquals("invalid_argument", errorCode("run_benchmark", JSONObject().put("id", "9.9")))
        assertEquals("invalid_argument", errorCode("run_benchmark", JSONObject().put("suite", "nope")))
        assertEquals(
            "invalid_argument",
            errorCode("run_benchmark", JSONObject().put("id", "3.5").put("repeats", 11)),
        )
        assertEquals("invalid_argument", errorCode("get_benchmark_result", JSONObject()))
        assertEquals(
            "job_not_found",
            errorCode("get_benchmark_result", JSONObject().put("jobId", "job-missing")),
        )
        assertEquals(
            "benchmark_not_run",
            errorCode("get_benchmark_result", JSONObject().put("id", "9.9")),
        )

        // Assisted 3.1 returns structured result + live samples model without forcing swipe/relaunch.
        val started = call("run_benchmark", JSONObject().put("id", "3.1"))
        val job = waitJob(started.getString("jobId"), 30_000)
        assertEquals("succeeded", job.getString("status"))
        val r = firstResult(job)
        assertEquals("3.1", r.getString("id"))
        assertEquals("visible", r.getString("mode"))
        assertTrue(r.getBoolean("assisted"))
        assertTrue(r.getString("instructions").isNotBlank())
        assertTrue(r.getJSONArray("samples") != null)
        assertTrue(r.has("context") && r.has("contextEnd") && r.has("cleanFailed"))

        val live = call("get_benchmark_result", JSONObject().put("id", "3.1"))
        assertEquals("3.1", live.getString("id"))
        assertTrue(live.getBoolean("assisted"))
        assertEquals("visible", live.getString("mode"))
        assertNotNull(live.getJSONArray("samples"))
        assertTrue(live.getJSONObject("context").has("abi"))
    }

    @Test
    fun mainPssBenchmarkNoisyFixtureResultLookupAndCancel() {
        // 3.6 visible main PSS / idle CPU, 2 repeats (2 s samples).
        val r = call(
            "run_benchmark",
            JSONObject().put("id", "3.6").put("repeats", 2).put("wait_for_idle", false),
        )
        val jid = r.getString("jobId")
        assertEquals("benchmark", r.getString("kind"))
        val job = waitJob(jid, 60_000)
        assertEquals("succeeded", job.getString("status"))
        val res = firstResult(job)
        assertEquals("3.6", res.getString("id"))
        assertEquals("visible", res.getString("mode"))
        assertTrue(res.getString("units").contains("MB"))
        val samples = res.getJSONArray("samples")
        assertEquals(2, samples.length())
        val s0 = samples.getJSONObject(0)
        assertTrue(s0.getDouble("pssMb") > 0.0)
        assertTrue(s0.has("cpuPercent"))
        assertTrue(res.getJSONObject("summary").has("pssMb"))
        assertTrue(res.getJSONObject("summary").has("cpuPercent"))
        assertEquals(40, res.getInt("varianceThresholdPct"))
        val ctx = res.getJSONObject("context")
        assertTrue(ctx.has("batteryLevelPct"))
        assertTrue(ctx.has("thermalStatus"))
        assertTrue(ctx.has("abi"))
        assertTrue(ctx.has("deviceModel"))
        assertTrue(ctx.has("foregroundApp"))
        assertTrue(res.has("contextEnd"))
        assertTrue(res.has("cleanFailed"))

        // get_benchmark_result by jobId == job snapshot; by id == persisted latest.
        val byJob = call("get_benchmark_result", JSONObject().put("jobId", jid))
        assertEquals(jid, byJob.getString("jobId"))
        val byJobResult = firstResult(byJob)
        assertEquals(samples.toString(), byJobResult.getJSONArray("samples").toString())
        val byId = call("get_benchmark_result", JSONObject().put("id", "3.6"))
        assertEquals(samples.toString(), byId.getJSONArray("samples").toString())

        // get_logs works on benchmark job.
        val snapshot = jobs.getLogs(jid, 0, 50, "all")
        assertTrue(snapshot.getJSONObject("logs").getInt("totalLines") > 0)

        // Noisy fixture (test-only) makes the next run clean:false with activity criteria.
        val fixture = McpTestFixtureImpl(context, domain.projects.projectsDir, domain.busy)
        assertTrue(fixture.benchmarkNoise(2))
        val noisyStart = call(
            "run_benchmark",
            JSONObject().put("id", "3.6").put("repeats", 1).put("wait_for_idle", false),
        )
        val noisyJob = waitJob(noisyStart.getString("jobId"), 60_000)
        assertEquals("succeeded", noisyJob.getString("status"))
        val noisy = firstResult(noisyJob)
        assertFalse(noisy.getBoolean("clean"))
        val failed = noisy.getJSONArray("cleanFailed")
        val reasons = (0 until failed.length()).map { failed.getString(it) }.toSet()
        assertTrue(
            "expected activity criterion in $reasons",
            reasons.any {
                it in setOf(
                    "test_noise", "user_input_during_run", "input_age_lt_30s",
                    "rusty_left_foreground_during_run", "rusty_not_foreground",
                )
            },
        )

        // Cancellable benchmark: 3.6 repeats 10 (>=20 s) stopped mid-run, busy released.
        val longStart = call(
            "run_benchmark",
            JSONObject().put("id", "3.6").put("repeats", 10).put("wait_for_idle", false),
        )
        val longId = longStart.getString("jobId")
        val deadline = System.currentTimeMillis() + 15_000
        var running = false
        while (System.currentTimeMillis() < deadline) {
            val j = jobs.getLogs(longId, 0, 20, "all")
            if (j.getString("status") == "running") {
                running = true
                break
            }
            if (j.getString("status") in setOf("succeeded", "failed", "cancelled", "stopped")) break
            Thread.sleep(50)
        }
        assertTrue("benchmark did not reach running", running)
        val stop = jobs.stop(longId, null)
        assertTrue(stop.getString("status") in setOf("cancelled", "stopped"))
        val final = waitJob(longId, 15_000)
        assertEquals("cancelled", final.getString("status"))
        assertFalse(domain.busy.isBusy(McpJobManager.CACHE_BUSY_KEY))
    }
}

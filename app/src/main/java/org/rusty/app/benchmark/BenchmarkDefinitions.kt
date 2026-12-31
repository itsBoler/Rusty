package org.rusty.app.benchmark

import org.json.JSONArray
import org.json.JSONObject

data class BenchmarkDef(
    val id: String,
    val name: String,
    val description: String,
    val units: String,
    val mode: String,
    val assisted: Boolean,
    val defaultRepeats: Int,
    val target: Long?,
    val metric: String,
)

/** M5 benchmark catalog 3.1-3.7 and suites. Modes are labels, never compared across modes. */
object BenchmarkDefinitions {
    val all: List<BenchmarkDef> = listOf(
        BenchmarkDef(
            "3.1",
            "Cold start (assisted)",
            "Process-start to Home-ready, recorded automatically on launch into Home; user swipes away and relaunches.",
            "ms",
            "visible",
            assisted = true,
            defaultRepeats = 1,
            target = 2000L,
            metric = "cold_start_ms",
        ),
        BenchmarkDef(
            "3.2",
            "Warm-up cold",
            "Clear the shared build cache and run a forced graphics warm-up from cold.",
            "ms",
            "headless",
            assisted = false,
            defaultRepeats = 1,
            target = 120000L,
            metric = "warmup_cold_ms",
        ),
        BenchmarkDef(
            "3.3",
            "First graphics build from cleared cache",
            "Clear the shared build cache and build the internal graphics benchmark project from cold.",
            "ms",
            "headless",
            assisted = false,
            defaultRepeats = 1,
            target = 120000L,
            metric = "graphics_cold_build_ms",
        ),
        BenchmarkDef(
            "3.4",
            "Warm project build (deps cached, small edit)",
            "Prebuilt internal terminal project; one-character edit then incremental build per repeat.",
            "ms",
            "headless",
            assisted = false,
            defaultRepeats = 3,
            target = 5000L,
            metric = "incremental_build_ms",
        ),
        BenchmarkDef(
            "3.5",
            "Warm-up warm (Retry warm-up)",
            "Forced warm-up with the shared build cache warm.",
            "ms",
            "headless",
            assisted = false,
            defaultRepeats = 3,
            target = 2000L,
            metric = "warmup_warm_ms",
        ),
        BenchmarkDef(
            "3.6",
            "Main-process PSS / idle CPU",
            "Idle 2 s sample per repeat of the main process PSS and CPU percent (100% = one core).",
            "MB, % (100%=1 core)",
            "visible",
            assisted = false,
            defaultRepeats = 3,
            target = null,
            metric = "main_pss_cpu",
        ),
        BenchmarkDef(
            "3.7",
            ":gfxshot-process PSS",
            "Headless :gfxshot triangle run (bundled when present, else internal project build); 2 s PSS sample of the isolated headless graphics process.",
            "MB",
            "headless",
            assisted = false,
            defaultRepeats = 3,
            target = null,
            metric = "gfxshot_pss_mb",
        ),
    )

    val suites: Map<String, List<String>> = mapOf(
        "fast" to listOf("3.4", "3.5", "3.6", "3.7"),
        "heavy" to listOf("3.2", "3.3"),
        "all" to listOf("3.1", "3.2", "3.3", "3.4", "3.5", "3.6", "3.7"),
    )

    val requiresToolchain: Set<String> = setOf("3.2", "3.3", "3.4", "3.5", "3.7")

    fun byId(id: String): BenchmarkDef? = all.firstOrNull { it.id == id }

    fun definitionJson(d: BenchmarkDef): JSONObject = JSONObject()
        .put("id", d.id)
        .put("name", d.name)
        .put("description", d.description)
        .put("units", d.units)
        .put("mode", d.mode)
        .put("assisted", d.assisted)
        .put("automated", !d.assisted)
        .put("defaultRepeats", d.defaultRepeats)
        .put("target", d.target ?: JSONObject.NULL)
        .put("metric", d.metric)

    fun listJson(): JSONObject {
        val arr = JSONArray()
        all.forEach { arr.put(definitionJson(it)) }
        return JSONObject().put("benchmarks", arr)
    }
}

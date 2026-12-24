package org.rusty.app.benchmark

import org.json.JSONObject

/** Shared summary math for benchmark samples; rounded to 3 decimals for stable JSON. */
object BenchmarkStats {
    fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    fun summarize(values: List<Double>): JSONObject {
        if (values.isEmpty()) {
            return JSONObject()
                .put("min", 0.0)
                .put("avg", 0.0)
                .put("median", 0.0)
                .put("max", 0.0)
                .put("spreadPct", 0.0)
        }
        val sorted = values.sorted()
        val min = sorted.first()
        val max = sorted.last()
        val avg = values.sum() / values.size
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        val spreadPct = if (median > 0.0) (max - min) / median * 100.0 else 0.0
        return JSONObject()
            .put("min", round3(min))
            .put("avg", round3(avg))
            .put("median", round3(median))
            .put("max", round3(max))
            .put("spreadPct", round3(spreadPct))
    }
}

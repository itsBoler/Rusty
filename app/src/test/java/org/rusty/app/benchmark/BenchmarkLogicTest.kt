package org.rusty.app.benchmark

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkLogicTest {

    @Test
    fun definitionsCoverCatalogSuitesModesAndDefaults() {
        val defs = BenchmarkDefinitions.all
        assertEquals(listOf("3.1", "3.2", "3.3", "3.4", "3.5", "3.6", "3.7"), defs.map { it.id })
        assertEquals(listOf("3.4", "3.5", "3.6", "3.7"), BenchmarkDefinitions.suites["fast"])
        assertEquals(listOf("3.2", "3.3"), BenchmarkDefinitions.suites["heavy"])
        assertEquals(7, BenchmarkDefinitions.suites["all"]?.size)
        assertEquals("headless", BenchmarkDefinitions.byId("3.7")?.mode)
        assertEquals("visible", BenchmarkDefinitions.byId("3.6")?.mode)
        assertEquals("visible", BenchmarkDefinitions.byId("3.1")?.mode)
        assertTrue(BenchmarkDefinitions.byId("3.1")?.assisted == true)
        assertFalse(BenchmarkDefinitions.byId("3.7")?.assisted == true)
        assertEquals(1, BenchmarkDefinitions.byId("3.2")?.defaultRepeats)
        assertEquals(1, BenchmarkDefinitions.byId("3.3")?.defaultRepeats)
        assertEquals(3, BenchmarkDefinitions.byId("3.4")?.defaultRepeats)
        assertEquals(3, BenchmarkDefinitions.byId("3.5")?.defaultRepeats)
        assertEquals(3, BenchmarkDefinitions.byId("3.6")?.defaultRepeats)
        assertEquals(3, BenchmarkDefinitions.byId("3.7")?.defaultRepeats)
        assertEquals(setOf("3.2", "3.3", "3.4", "3.5"), BenchmarkDefinitions.requiresToolchain)
        val json = BenchmarkDefinitions.listJson()
        assertEquals(7, json.getJSONArray("benchmarks").length())
        val first = json.getJSONArray("benchmarks").getJSONObject(0)
        assertTrue(first.getBoolean("assisted"))
        assertFalse(first.getBoolean("automated"))
    }

    @Test
    fun summaryComputesMedianAverageSpreadAndBoundaries() {
        val s = BenchmarkStats.summarize(listOf(100.0, 120.0, 140.0))
        assertEquals(100.0, s.getDouble("min"), 0.0001)
        assertEquals(140.0, s.getDouble("max"), 0.0001)
        assertEquals(120.0, s.getDouble("avg"), 0.0001)
        assertEquals(120.0, s.getDouble("median"), 0.0001)
        assertEquals(33.333, s.getDouble("spreadPct"), 0.01)

        val even = BenchmarkStats.summarize(listOf(10.0, 30.0))
        assertEquals(20.0, even.getDouble("median"), 0.0001)
        assertEquals(100.0, even.getDouble("spreadPct"), 0.0001)

        val empty = BenchmarkStats.summarize(emptyList())
        assertEquals(0.0, empty.getDouble("spreadPct"), 0.0001)
        assertEquals(JSONObject.NULL, JSONObject().put("x", empty.opt("min")).opt("x"))
    }

    @Test
    fun thermalNamesAndRanksMapModerateThreshold() {
        assertEquals(0, BenchmarkContext.thermalRank("none"))
        assertEquals(1, BenchmarkContext.thermalRank("light"))
        assertEquals(2, BenchmarkContext.thermalRank("moderate"))
        assertEquals(6, BenchmarkContext.thermalRank("shutdown"))
        assertEquals("moderate", BenchmarkContext.thermalName(2))
        assertEquals("unknown", BenchmarkContext.thermalName(99))
    }
}

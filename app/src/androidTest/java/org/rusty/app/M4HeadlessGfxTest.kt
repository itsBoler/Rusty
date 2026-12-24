package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** M4 emulator integration: :gfxshot screenshot + equal-window frame stats of bundled triangle. */
@RunWith(AndroidJUnit4::class)
class M4HeadlessGfxTest {
    @Test
    fun screenshotAndFrameStatsBundledTriangle() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val program = File(ctx.applicationInfo.nativeLibraryDir, "libgfx_triangle.so")
        assertTrue("bundled libgfx_triangle.so missing", program.isFile)
        val dir = File(ctx.filesDir, "m4test").apply { mkdirs() }
        val shotReq = JSONObject()
            .put("requestId", "ci-shot")
            .put("mode", "screenshot")
            .put("project", "ci")
            .put("program", program.absolutePath)
            .put("width", 320)
            .put("height", 200)
            .put("timeoutMs", 10_000)
            .put("resultPath", File(dir, "shot_result.txt").absolutePath)
        val shot = HeadlessGfxClient.request(ctx, shotReq, 15_000)
        assertTrue("screenshot failed: $shot", shot.optBoolean("ok"))
        val meta = shot.getJSONObject("metadata")
        assertEquals(320, meta.getInt("width"))
        assertEquals(200, meta.getInt("height"))
        val png = File(shot.getString("pngPrivate"))
        assertTrue("png missing/empty", png.isFile && png.length() > 1000)
        runCatching { png.delete() }

        val statsPath = File(dir, "stats.json").absolutePath
        val statsReq = JSONObject()
            .put("requestId", "ci-stats")
            .put("mode", "frame_stats")
            .put("project", "ci")
            .put("program", program.absolutePath)
            .put("width", 320)
            .put("height", 200)
            .put("measurementWindowMs", 500)
            .put("timeoutMs", 15_000)
            .put("resultPath", File(dir, "stats_result.txt").absolutePath)
            .put("statsPath", statsPath)
        val statsResp = HeadlessGfxClient.request(ctx, statsReq, 20_000)
        assertTrue("stats failed: $statsResp", statsResp.optBoolean("ok"))
        val stats = statsResp.getJSONObject("stats")
        assertTrue("window not complete: $stats", stats.optBoolean("windowComplete"))
        assertTrue("no intervals: $stats", stats.optInt("intervals", 0) > 0)
        assertTrue("fps <= 0: $stats", stats.optDouble("fps", 0.0) > 0.0)
        assertTrue("missing interval stats: $stats", stats.optJSONObject("interval") != null)
    }
}

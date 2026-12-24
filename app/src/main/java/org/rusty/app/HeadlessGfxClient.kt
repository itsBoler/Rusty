package org.rusty.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.rusty.app.graphics.GfxStatusStore

/** Main-process client for the headless :gfxshot bound service. */
object HeadlessGfxClient {
    fun request(context: Context, payload: JSONObject, timeoutMs: Long): JSONObject {
        val first = requestOnce(context, payload, timeoutMs)
        if (!first.optBoolean("_connectFailed", false)) return first
        val second = requestOnce(context, payload, timeoutMs)
        if (!second.optBoolean("_connectFailed", false)) return second
        return error("gfx_unavailable", "Headless graphics service did not connect")
    }

    private fun requestOnce(context: Context, payload: JSONObject, timeoutMs: Long): JSONObject {
        val app = context.applicationContext
        val startedAt = System.currentTimeMillis()
        val worker = HandlerThread("gfxshot-client").apply { start() }
        val response = AtomicReference<JSONObject?>()
        val finished = CountDownLatch(1)
        val died = AtomicBoolean(false)
        val replyHandler = Handler(worker.looper) { msg ->
            val text = msg.data.getString(HeadlessGraphicsService.KEY_RESPONSE)
            if (text != null) response.set(runCatching { JSONObject(text) }.getOrNull())
            finished.countDown()
            true
        }
        val connected = CountDownLatch(1)
        val messenger = AtomicReference<Messenger?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                messenger.set(service?.let { Messenger(it) })
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                died.set(true)
                finished.countDown()
            }

            override fun onBindingDied(name: ComponentName?) {
                died.set(true)
                finished.countDown()
            }
        }
        var bound = false
        try {
            bound = app.bindService(
                Intent(app, HeadlessGraphicsService::class.java), connection, Context.BIND_AUTO_CREATE,
            )
            if (!bound) return error("_connectFailed", "Could not bind headless graphics service").put("_connectFailed", true)
            if (!connected.await(12, TimeUnit.SECONDS) || messenger.get() == null) {
                return error("_connectFailed", "Headless graphics service did not connect").put("_connectFailed", true)
            }
            val msg = Message.obtain(null, HeadlessGraphicsService.MSG_REQUEST).apply {
                data = Bundle().apply { putString(HeadlessGraphicsService.KEY_REQUEST, payload.toString()) }
                replyTo = Messenger(replyHandler)
            }
            messenger.get()!!.send(msg)
            val wait = timeoutMs.coerceAtLeast(1000L)
            val completed = finished.await(wait, TimeUnit.MILLISECONDS)
            val resp = response.get()
            if (resp != null) return resp
            val resultPath = payload.optString("resultPath")
            val mode = payload.optString("mode")
            val requestId = payload.optString("requestId")
            val outcome = if (resultPath.isNotEmpty()) {
                runCatching { File(resultPath).takeIf { it.isFile }?.readText()?.trim().orEmpty() }.getOrDefault("")
            } else ""
            val watchdog = if (resultPath.isNotEmpty()) {
                runCatching { File("$resultPath.watchdog").takeIf { it.isFile }?.readText()?.trim().orEmpty() }.getOrDefault("")
            } else ""
            if (watchdog == "gfx_timeout") {
                GfxStatusStore.updateHeadless(
                    app, "finished", mode = mode, requestId = requestId,
                    error = error("gfx_timeout", "Headless graphics timed out"),
                )
                return error("gfx_timeout", "Headless graphics timed out")
            }
            if (watchdog == "stopped") {
                return error("stopped", "Headless graphics stopped by user")
            }
            val reason = if (died.get() || outcome.startsWith("program crashed")) {
                exitReason(app, startedAt) ?: outcome.ifEmpty { "program crashed (process exited unexpectedly)" }
            } else ""
            if (outcome.startsWith("program panicked")) return error("program_panicked", outcome)
            if (reason.isNotEmpty()) {
                val msg = if (reason.startsWith("program crashed")) reason else "program crashed: $reason"
                GfxStatusStore.updateHeadless(
                    app, "crashed", mode = mode, requestId = requestId, outcome = msg,
                    crashReason = msg, error = error("program_crashed", msg),
                )
                return error("program_crashed", msg)
            }
            if (outcome.startsWith("wgpu init failed")) return error("gfx_init_failed", outcome)
            if (died.get()) {
                val msg = "program crashed (headless graphics process exited unexpectedly)"
                GfxStatusStore.updateHeadless(
                    app, "crashed", mode = mode, requestId = requestId, outcome = msg,
                    crashReason = msg, error = error("program_crashed", msg),
                )
                return error("program_crashed", msg)
            }
            return error(
                "gfx_timeout",
                "Headless graphics timed out" + if (!completed) "" else " (no response)",
            )
        } catch (t: Throwable) {
            return error("gfx_unavailable", "${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { if (bound) app.unbindService(connection) }
            runCatching { worker.quitSafely() }
        }
    }

    fun stop(context: Context, requestId: String) {
        val app = context.applicationContext
        val connected = CountDownLatch(1)
        val messenger = AtomicReference<Messenger?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                messenger.set(service?.let { Messenger(it) })
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        var bound = false
        try {
            bound = app.bindService(
                Intent(app, HeadlessGraphicsService::class.java), connection, Context.BIND_AUTO_CREATE,
            )
            if (!bound) return
            if (!connected.await(3, TimeUnit.SECONDS)) return
            val msg = Message.obtain(null, HeadlessGraphicsService.MSG_STOP).apply {
                data = Bundle().apply { putString(HeadlessGraphicsService.KEY_REQUEST_ID, requestId) }
            }
            messenger.get()?.send(msg)
            Thread.sleep(100)
        } catch (_: Throwable) {
        } finally {
            runCatching { if (bound) app.unbindService(connection) }
        }
    }

    private fun exitReason(context: Context, sinceMs: Long): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val proc = "${context.packageName}:gfxshot"
        val info = runCatching {
            am.getHistoricalProcessExitReasons(null, 0, 8)
                .filter { it.processName == proc && it.timestamp >= sinceMs - 2000 }
                .maxByOrNull { it.timestamp }
        }.getOrNull() ?: return null
        return when (info.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_SIGNALED -> {
                if (info.status > 0) "program crashed (${GraphicsExit.signalName(info.status)})"
                else "program crashed"
            }
            ApplicationExitInfo.REASON_ANR -> "program not responding (killed by the system)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "program killed (low memory)"
            ApplicationExitInfo.REASON_CRASH -> "program crashed"
            else -> null
        }
    }

    private fun error(code: String, message: String): JSONObject =
        JSONObject().put("ok", false).put("code", code).put("message", message)
}

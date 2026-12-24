package org.rusty.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.view.Gravity
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.rusty.app.graphics.GfxDownloads
import org.rusty.app.graphics.GraphicsHost

/**
 * Throwaway step-1 concurrency gate: launches visible :gfx rendering the triangle program,
 * waits for its heartbeat (frames rendering), then binds :gfxshot and captures a headless
 * screenshot while :gfx continues, and verifies the :gfx heartbeat keeps advancing.
 * Writes PNG/reports to Download/RustyM4Spike. Not part of the final M4 UI.
 */
class M4Step1Activity : Activity() {
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private var serviceMessenger: Messenger? = null
    private var bound = false
    private var clientThread: HandlerThread? = null
    private val connected = CountDownLatch(1)
    private val responseRef = AtomicReference<String?>()
    private val responseLatch = CountDownLatch(1)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            serviceMessenger = service?.let { Messenger(it) }
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceMessenger = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 13f
            setPadding(28, 28, 28, 28)
            gravity = Gravity.TOP or Gravity.START
            text = "M4 step-1 concurrency gate starting…\nvisible :gfx + headless :gfxshot"
        }
        setContentView(status)

        val work = File(filesDir, "m4step1").apply { mkdirs() }
        val visibleResult = File(work, "visible_result.txt").apply { delete() }
        File("${visibleResult.absolutePath}.hb").delete()
        val program = GraphicsHost.bundledProgram(this, "libgfx_triangle.so")
        bindService(Intent(this, HeadlessGraphicsService::class.java), connection, Context.BIND_AUTO_CREATE)
        bound = true
        val visibleIntent = Intent(this, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, program)
            .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, visibleResult.absolutePath)
            .putExtra(GraphicsActivity.EXTRA_AUTO_STOP_MS, 15_000L)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(visibleIntent)
        Thread { runGate(program, visibleResult) }.start()
    }

    private fun runGate(program: String, visibleResult: File) {
        var phase = "waiting_for_visible_heartbeat"
        try {
            val hb = File("${visibleResult.absolutePath}.hb")
            val visibleDeadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < visibleDeadline) {
                if (hb.isFile && gfxProcessAlive()) break
                Thread.sleep(50)
            }
            val visibleStarted = hb.isFile && gfxProcessAlive()
            val visibleHearbeatBefore = if (hb.isFile) hb.lastModified() else 0L
            if (!visibleStarted) {
                writeReport(JSONObject().put("ok", false).put("error", "visible :gfx did not render/heartbeat"))
                return
            }
            phase = "binding_gfxshot"
            if (!connected.await(10, TimeUnit.SECONDS)) {
                writeReport(JSONObject().put("ok", false).put("error", "gfxshot bind timeout"))
                return
            }
            val messenger = serviceMessenger ?: run {
                writeReport(JSONObject().put("ok", false).put("error", "gfxshot messenger null"))
                return
            }
            val clientThread = HandlerThread("m4step1-client").apply { start() }
            this.clientThread = clientThread
            val clientHandler = Handler(clientThread.looper) { msg ->
                responseRef.set(msg.data.getString(HeadlessGraphicsService.KEY_RESPONSE))
                responseLatch.countDown()
                true
            }
            val request = JSONObject()
                .put("requestId", "step1")
                .put("program", program)
                .put("width", 640)
                .put("height", 480)
                .put("timeoutMs", 8000)
                .put("resultPath", File(filesDir, "m4step1/gfxshot_result.txt").absolutePath)
            val msg = Message.obtain(null, 1).apply {
                data = Bundle().apply { putString(HeadlessGraphicsService.KEY_REQUEST, request.toString()) }
                replyTo = Messenger(clientHandler)
            }
            phase = "sending_gfxshot_request"
            messenger.send(msg)
            if (!responseLatch.await(12, TimeUnit.SECONDS)) {
                writeReport(JSONObject().put("ok", false).put("error", "gfxshot response timeout"))
                return
            }
            val response = JSONObject(responseRef.get() ?: "{}")
            // Confirm visible :gfx is still alive and its heartbeat advances after capture.
            val aliveAfter = gfxProcessAlive()
            val hbBeforeContinue = if (hb.isFile) hb.lastModified() else 0L
            var visibleContinued = false
            val continueEnd = SystemClock.elapsedRealtime() + 4_000
            while (SystemClock.elapsedRealtime() < continueEnd) {
                val m = if (hb.isFile) hb.lastModified() else 0L
                if (m > hbBeforeContinue && gfxProcessAlive()) {
                    visibleContinued = true
                    break
                }
                Thread.sleep(50)
            }
            val visibleOutcome = if (visibleResult.isFile) visibleResult.readText().trim() else ""
            val report = JSONObject()
                .put("ok", response.optBoolean("ok") && visibleContinued && aliveAfter)
                .put("phase", "done")
                .put("mainProcess", Application.getProcessName())
                .put("visibleProcessAliveBefore", true)
                .put("visibleProcessAliveAfterCapture", aliveAfter)
                .put("visibleHeartbeatBeforeMs", visibleHearbeatBefore)
                .put("visibleContinuedAfterCapture", visibleContinued)
                .put("visibleHeartbeatAfterMs", if (hb.isFile) hb.lastModified() else 0L)
                .put("visibleOutcome", visibleOutcome)
                .put("gfxshot", response)
            writeReport(report)
            main.post {
                status.text = "M4 step-1 result\n" + report.toString(2)
            }
        } catch (t: Throwable) {
            writeReport(
                JSONObject().put("ok", false).put("phase", phase)
                    .put("error", "${t.javaClass.simpleName}: ${t.message}"),
            )
        }
    }

    private fun writeReport(report: JSONObject) {
        val text = buildString {
            appendLine("M4 STEP1 CONCURRENCY GATE — visible :gfx + headless :gfxshot")
            appendLine("process=${Application.getProcessName()}")
            appendLine("androidSdk=${android.os.Build.VERSION.SDK_INT}")
            appendLine(report.toString(2))
        }
        val saved = runCatching {
            GfxDownloads.saveBytes(this, "m4_step1_report.txt", "text/plain", text.toByteArray())
        }.getOrElse { "save failed: ${it.message}" }
        main.post {
            if (!::status.isInitialized || isDestroyed) return@post
            status.text = (if (status.text.startsWith("M4")) "M4 step-1" else status.text.toString()) + "\nreport=$saved"
        }
    }

    private fun gfxProcessAlive(): Boolean {
        val am = getSystemService(ActivityManager::class.java) ?: return false
        val name = "$packageName:gfx"
        return am.runningAppProcesses?.any { it.processName == name } == true
    }

    override fun onDestroy() {
        runCatching { if (bound) unbindService(connection) }
        runCatching { clientThread?.quitSafely() }
        super.onDestroy()
    }
}

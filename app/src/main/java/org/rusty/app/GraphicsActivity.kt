package org.rusty.app

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import org.rusty.app.graphics.GraphicsHost

/**
 * Graphics viewport: owns a [SurfaceView], runs a compiled Rusty graphics program
 * against it, and provides Run / Stop / Restart controls and a status line. Handles
 * surface create/resize/destroy and activity pause/resume.
 */
class GraphicsActivity : ComponentActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var status: TextView
    private lateinit var programPath: String
    private var resultPath: String = ""
    private var lastWidth = 0
    private var lastHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        programPath = intent.getStringExtra(EXTRA_PROGRAM)
            ?: GraphicsHost.bundledProgram(this, "libgfx_triangle.so")
        resultPath = intent.getStringExtra(EXTRA_RESULT_PATH) ?: ""

        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setPadding(24, 24, 24, 24)
            text = "Idle"
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(button("Stop") { stopProgram() })
            addView(button("Restart") { restart() })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(
                surfaceView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ),
            )
            addView(status)
            addView(controls)
        }
        setContentView(root)
    }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun setStatus(text: String) {
        runOnUiThread { status.text = text }
    }

    private fun startProgram(width: Int, height: Int) {
        val ok = GraphicsHost.start(programPath, surfaceView.holder.surface, width, height, resultPath)
        setStatus(if (ok) "Running" else "Failed to load program")
    }

    private fun stopProgram() {
        GraphicsHost.stop()
        setStatus("Stopped")
    }

    private fun restart() {
        GraphicsHost.stop()
        val w = if (lastWidth > 0) lastWidth else surfaceView.width
        val h = if (lastHeight > 0) lastHeight else surfaceView.height
        if (w > 0 && h > 0) startProgram(w, h)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        lastWidth = width
        lastHeight = height
        if (!GraphicsHost.started || GraphicsHost.stopped) {
            startProgram(width, height)
        } else {
            GraphicsHost.event(GraphicsHost.EVENT_RESIZED, width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        GraphicsHost.event(GraphicsHost.EVENT_DESTROYED)
    }

    override fun onPause() {
        super.onPause()
        GraphicsHost.event(GraphicsHost.EVENT_PAUSE)
    }

    override fun onResume() {
        super.onResume()
        GraphicsHost.event(GraphicsHost.EVENT_RESUME)
    }

    override fun onDestroy() {
        GraphicsHost.stop()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROGRAM = "program"
        const val EXTRA_RESULT_PATH = "resultPath"
    }
}

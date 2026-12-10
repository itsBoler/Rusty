package org.rusty.app

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import org.rusty.app.graphics.GraphicsHost

/**
 * Hosts a [SurfaceView] and runs a compiled Rusty graphics program against it through
 * [GraphicsHost]. Used by the graphics runner (and by the emulator lifecycle test).
 */
class GraphicsActivity : ComponentActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var programPath: String
    private var resultPath: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        programPath = intent.getStringExtra(EXTRA_PROGRAM)
            ?: GraphicsHost.bundledProgram(this, "libgfx_probe.so")
        resultPath = intent.getStringExtra(EXTRA_RESULT_PATH) ?: ""
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        setContentView(FrameLayout(this).apply { addView(surfaceView) })
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!GraphicsHost.started) {
            GraphicsHost.start(programPath, holder.surface, width, height, resultPath)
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

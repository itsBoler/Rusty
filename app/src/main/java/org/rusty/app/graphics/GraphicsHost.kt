package org.rusty.app.graphics

import android.content.Context
import android.view.Surface
import java.io.File

/**
 * JNI bridge to `librusty_graphics.so`. Owns the Android surface lifetime and drives
 * a compiled user graphics program (a `cdylib` in `nativeLibraryDir` or `filesDir`).
 */
object GraphicsHost {
    init {
        System.loadLibrary("rusty_graphics")
    }

    // Event kinds, mirroring rusty-abi.
    const val EVENT_CREATED = 0
    const val EVENT_RESIZED = 1
    const val EVENT_DESTROYED = 2
    const val EVENT_PAUSE = 3
    const val EVENT_RESUME = 4
    const val EVENT_TOUCH_DOWN = 5
    const val EVENT_TOUCH_MOVE = 6
    const val EVENT_TOUCH_UP = 7
    const val EVENT_TOUCH_CANCEL = 8

    @Volatile
    var started = false
        private set

    @Volatile
    var stopped = false
        private set

    private external fun nativeRedirectOutput(path: String)
    private external fun nativeStart(path: String, surface: Surface, width: Int, height: Int, resultPath: String, statsPath: String, windowMs: Int): Boolean
    private external fun nativeEvent(kind: Int, width: Int, height: Int)
    private external fun nativeTouch(kind: Int, pointerId: Int, x: Float, y: Float)
    private external fun nativeStop()
    private external fun nativeExited(): Boolean
    private external fun nativeReset()

    /**
     * Clear per-run native/Kotlin state. Call at the start of each graphics activity: the
     * `:gfx` process can be reused across programs, and stale `started`/`exited` state
     * otherwise makes a new program skip starting and read the previous outcome.
     */
    @Synchronized
    fun reset() {
        nativeReset()
        started = false
        stopped = false
    }

    /** Redirect stdout/stderr of the graphics process to a log file (for the terminal). */
    fun redirectOutput(path: String) {
        nativeRedirectOutput(path)
    }

    fun start(
        path: String,
        surface: Surface,
        width: Int,
        height: Int,
        resultPath: String = "",
        statsPath: String = "",
        windowMs: Int = 3000,
    ): Boolean {
        stopped = false
        val ok = nativeStart(path, surface, width, height, resultPath, statsPath, windowMs)
        started = ok
        return ok
    }

    fun event(kind: Int, width: Int = 0, height: Int = 0) {
        nativeEvent(kind, width, height)
    }

    /** Forward one touch event to the running program; coordinates are surface pixels. */
    fun touch(kind: Int, pointerId: Int, x: Float, y: Float) {
        if (started && !stopped) nativeTouch(kind, pointerId, x, y)
    }

    fun stop() {
        if (started && !stopped) {
            nativeStop()
            stopped = true
        }
    }

    /** Whether the program's loop thread has finished (clean exit, panic, or stop). */
    fun exited(): Boolean = nativeExited()

    /** Absolute path to a bundled graphics program in `nativeLibraryDir`. */
    fun bundledProgram(context: Context, name: String): String =
        File(context.applicationInfo.nativeLibraryDir, name).absolutePath
}

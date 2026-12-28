package org.rusty.app

import android.content.Context

/** Main-process bridge between the standard viewport menu commands and the active session. */
object StandardRunRegistry {
    interface Callback {
        fun stop()
        fun restart()
    }

    @Volatile
    private var callback: Callback? = null

    fun register(cb: Callback) {
        callback = cb
    }

    fun clear(cb: Callback) {
        if (callback === cb) callback = null
    }

    fun stop(context: Context) {
        val cb = callback
        if (cb != null) cb.stop() else StandardProcess.kill(context)
    }

    fun restart(context: Context) {
        val cb = callback
        if (cb != null) cb.restart() else StandardProcess.kill(context)
    }
}

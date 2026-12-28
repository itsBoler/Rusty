package org.rusty.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives Stop/Restart commands from the standard viewport chrome running in the
 * dedicated `:gfxna` process. Runs in the editor's main process so the commands reach
 * the active [StandardRunSession] rather than killing the window that sent them.
 */
class StandardRunCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        when (intent?.action) {
            ACTION_STOP -> StandardRunRegistry.stop(appContext)
            ACTION_RESTART -> StandardRunRegistry.restart(appContext)
        }
    }

    companion object {
        const val ACTION_STOP = "org.rusty.app.action.STANDARD_RUN_STOP"
        const val ACTION_RESTART = "org.rusty.app.action.STANDARD_RUN_RESTART"
    }
}

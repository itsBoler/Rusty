package org.rusty.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process

/** Runs inside the dedicated `:gfxna` process and terminates it on Stop/Restart. */
class StandardGfxnaControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == StandardProcess.ACTION_KILL) {
            Process.killProcess(Process.myPid())
        }
    }
}

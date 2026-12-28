package org.rusty.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process

/** Runs inside the dedicated `:gfxna` process and terminates it on Stop/Restart. */
class StandardGfxnaControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == StandardProcess.ACTION_KILL) {
            val target = intent.getIntExtra(StandardProcess.EXTRA_TARGET_PID, -1)
            if (target == -1 || target == Process.myPid()) {
                Process.killProcess(Process.myPid())
            }
        }
    }
}

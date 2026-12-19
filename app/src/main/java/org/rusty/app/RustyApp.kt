package org.rusty.app

import android.app.Application
import org.rusty.app.toolchain.WarmUpState
import org.rusty.app.toolchain.WrapperBin

/**
 * Process-wide memory-pressure hook. `onTrimMemory` drops the memoized wrapper fingerprint
 * and trims the warm-up log **only** — it deliberately does not cancel a pending warm-up
 * and never touches the on-disk build cache (wiping it would cause a rebuild storm).
 */
class RustyApp : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        WrapperBin.clearMemo()
        WarmUpState.trimLog()
    }
}
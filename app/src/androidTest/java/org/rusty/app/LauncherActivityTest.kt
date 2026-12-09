package org.rusty.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the installed app exposes a discoverable launcher activity
 * (ACTION_MAIN + CATEGORY_LAUNCHER) that is exported and enabled, so it appears in
 * the app drawer and can be launched. Guards against launcher regressions.
 */
@RunWith(AndroidJUnit4::class)
class LauncherActivityTest {

    @Test
    fun mainActivityIsDiscoverableAsLauncher() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName)
        val resolved = context.packageManager.queryIntentActivities(intent, 0)

        assertTrue("No MAIN/LAUNCHER activity for ${context.packageName}", resolved.isNotEmpty())
        assertTrue(
            "MainActivity not among launcher activities: ${resolved.map { it.activityInfo.name }}",
            resolved.any { it.activityInfo.name == "org.rusty.app.MainActivity" },
        )

        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0,
        )
        assertTrue("MainActivity must be exported", info.exported)
        assertTrue("MainActivity must be enabled", info.enabled)
    }
}
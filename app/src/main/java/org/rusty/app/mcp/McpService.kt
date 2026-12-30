package org.rusty.app.mcp

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.io.File
import org.rusty.app.BuildConfig
import org.rusty.app.R
import org.rusty.app.GraphicsActivity
import org.rusty.app.RustyApp
import org.rusty.app.UiProbe
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.toolchain.ToolchainManager

/**
 * Foreground service hosting the loopback-only MCP endpoint while AI access is enabled in
 * Settings. Holds a partial wake lock so the server stays reachable while the screen is off;
 * the wake lock and port are released on stop/disable.
 */
class McpService : Service() {
    private var server: McpHttpServer? = null
    private var startingServer = false

    @Volatile
    private var destroyed = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // Test-only endpoints must never survive a service restart.
        McpRuntime.resetTestMode()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI access", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Local MCP server for the AI agent"
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!McpRuntime.isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val foregroundOk = runCatching { startForeground(NOTIF_ID, notification()) }.isSuccess
        if (!foregroundOk) {
            McpRuntime.status.serverError("Foreground start rejected by Android; enable AI access from Settings while Rusty is open.")
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        ensureServerStarted()
        return START_STICKY
    }

    @Synchronized
    private fun ensureServerStarted() {
        if (server?.isRunning == true || startingServer) return
        startingServer = true
        McpRuntime.status.serverStarting()
        val appContext = applicationContext
        Thread({
            try {
                val token = McpTokenStore.getOrCreate(appContext)
                val domain = (appContext as RustyApp).domain
                val manager = domain.projects
                val sdkDir = {
                    val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
                    val tc = abi?.let {
                        ToolchainManager(appContext.filesDir, it).installedOrNull()
                            ?: ToolchainManager(File(appContext.filesDir, "validation"), it).installedOrNull()
                    }
                    tc?.let { File(it.prefix, "sdk") }
                }
                val tools = McpCombinedTools(
                    McpCombinedTools(
                        McpCombinedTools(
                            McpTools(
                                manager = manager,
                                busy = domain.busy,
                                sdkDir = sdkDir,
                                guideText = {
                                    appContext.resources.openRawResource(org.rusty.app.R.raw.rusty_guide).bufferedReader().use { it.readText() }
                                },
                            ),
                            McpM3Tools(appContext, domain),
                        ),
                        McpM3bTools(appContext, domain),
                    ),
                    McpCombinedTools(
                        McpM4Tools(appContext, domain),
                        McpM5Tools(appContext, domain),
                    ),
                )
                val configuredPort = McpRuntime.configuredPort(appContext)
                McpRuntime.status.setFixedPort(configuredPort)
                val srv = McpHttpServer(
                    token = token,
                    appVersion = BuildConfig.VERSION_NAME,
                    abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
                    projects = {
                        manager.list().map { project ->
                            McpProject(project.name, project.kind.name.lowercase())
                        }
                    },
                    status = McpRuntime.status,
                    fixedPort = configuredPort,
                    tools = tools,
                    testFixture = McpTestFixtureImpl(appContext, { manager.projectsDir }, domain.busy) { name ->
                        val proj = manager.list().firstOrNull { it.name == name }
                        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
                        val tc = abi?.let {
                            ToolchainManager(appContext.filesDir, it).installedOrNull()
                                ?: ToolchainManager(File(appContext.filesDir, "validation"), it).installedOrNull()
                        }
                        if (proj == null || proj.kind != org.rusty.app.projects.ProjectManager.Kind.Graphics || tc == null) {
                            false
                        } else {
                            val lib = File(
                                ProjectBuilder.targetDir(appContext),
                                "${tc.triple}/debug/lib${name.replace('-', '_')}.so",
                            )
                            if (!lib.isFile) {
                                false
                            } else {
                                val result = File(appContext.filesDir, "mcp/gfx/visible-fixture-$name.txt").apply {
                                    parentFile?.mkdirs()
                                    delete()
                                }
                                File("${result.absolutePath}.hb").delete()
                                appContext.startActivity(
                                    Intent(appContext, GraphicsActivity::class.java)
                                        .putExtra(GraphicsActivity.EXTRA_PROGRAM, lib.absolutePath)
                                        .putExtra(GraphicsActivity.EXTRA_PROJECT, name)
                                        .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, result.absolutePath)
                                        .putExtra(GraphicsActivity.EXTRA_AUTO_STOP_MS, 12000L)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                                true
                            }
                        }
                    },
                    testMode = { McpRuntime.testMode.value },
                    uiState = { UiProbe.snapshotJson() },
                )
                srv.start()
                synchronized(this) {
                    if (destroyed) {
                        srv.stop()
                    } else {
                        server = srv
                    }
                    startingServer = false
                }
            } catch (t: Throwable) {
                synchronized(this) { startingServer = false }
                McpRuntime.status.serverError("MCP server failed to start: ${t.message ?: t.javaClass.simpleName}")
            }
        }, "rusty-mcp-start").apply { isDaemon = true }.start()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Rusty:mcp-server").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun notification() =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Rusty")
            .setContentText("AI access active — MCP on 127.0.0.1")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        McpRuntime.resetTestMode()
        runCatching { (application as? RustyApp)?.domain?.mcpJobs?.cancelAll() }
        runCatching { (application as? RustyApp)?.domain?.closeAnalyzer() }
        synchronized(this) {
            server?.stop()
            server = null
            startingServer = false
        }
        McpRuntime.status.serverStopped()
        releaseWakeLock()
        runCatching { stopForeground(true) }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "rusty-mcp"
        const val NOTIF_ID = 4102
    }
}

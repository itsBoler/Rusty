package org.rusty.app.compilation

import java.io.File
import org.json.JSONObject
import org.rusty.app.toolchain.ToolchainManager

/** Everything needed to invoke cargo for one target ABI. */
data class BuildEnvironment(
    val toolchain: ToolchainManager.Installed,
    val nativeLibDir: File,
    /**
     * Stable directory holding the RUSTC/linker wrappers (see [WrapperBin]). Defaults to
     * [nativeLibDir] for tests/validation; production passes the stable copy so app updates
     * do not change cargo's linker path and invalidate the cache.
     */
    val wrapperDir: File = nativeLibDir,
    /** clang target incl. API level, e.g. `aarch64-linux-android31`. */
    val clangTarget: String,
    /** Rust target triple, e.g. `aarch64-linux-android`. */
    val triple: String,
    val targetDir: File,
    val cargoHome: File,
    /** Capture cargo's fingerprint decisions. Debug-only; off in release builds. */
    val captureFingerprint: Boolean = false,
)

/** Result of a compile attempt. Output is bounded; diagnostics are parsed incrementally. */
data class BuildResult(
    val success: Boolean,
    val sharedLibrary: File?,
    val diagnostics: List<Diagnostic>,
    val output: String,
    val exitCode: Int?,
    /** Crates actually recompiled across every cargo invocation in this build. */
    val compiled: Int = 0,
    /** Crates reported fresh (not recompiled) across every invocation. */
    val fresh: Int = 0,
    /** Names of the crates that were recompiled (for diagnostics). */
    val compiledCrates: List<String> = emptyList(),
    /** Recompiled crates as `name@version` where cargo reported a version. */
    val compiledCrateIds: List<String> = emptyList(),
    /** Time spent inside cargo (excluding the separate fetch phase). */
    val cargoMs: Long = 0,
    /** Approximate per-crate compile milliseconds (from the streaming "Compiling" gap). */
    val crateMillis: Map<String, Long> = emptyMap(),
    /** Filtered cargo fingerprint "dirty" reasons (only when captureFingerprint is set). */
    val fingerprintDirty: List<String> = emptyList(),
    /** Human `phase timing: …` summary; kept out of the visible build log. */
    val phaseTiming: String = "",
    /** Cache decision line; kept out of the visible build log. */
    val cacheLine: String = "",
    /** Graphics lock note; kept out of the visible build log. */
    val lockLine: String = "",
)

/** Receives each line of a process's stdout/stderr as it is produced (never buffered whole). */
interface OutputSink {
    fun stdout(line: String)
    fun stderr(line: String)
}

/** Runs an external process, streaming each line to [sink]; returns its exit code. */
fun interface ProcessRunner {
    fun run(argv: List<String>, env: Map<String, String>, workingDir: File, sink: OutputSink): Int
}

/** The most recent line-oriented retention caps. */
internal const val MAX_LOG_BYTES = 1 shl 20 // 1 MB of stdout and 1 MB of stderr retained
internal const val MAX_DIAGNOSTICS = 1000
internal const val MAX_DIRTY_REASONS = 80

/** True for cargo's fingerprint trace lines (only present when CARGO_LOG is enabled). */
internal fun isFingerprintTrace(line: String): Boolean =
    line.contains("cargo::core::compiler::fingerprint")

/**
 * Convert one cargo stdout line into a human log line. Non-JSON stdout passes through;
 * cargo JSON records are dropped except `compiler-message`, whose rustc-rendered text is
 * kept so errors and warnings remain readable without raw JSON noise.
 */
internal fun cleanCargoStdoutLine(line: String): String? {
    val obj = runCatching { JSONObject(line) }.getOrNull()
    if (obj == null || !obj.has("reason")) return line
    if (obj.optString("reason") == "compiler-message") {
        val text = obj.optJSONObject("message")?.optString("rendered").orEmpty()
        if (text.isNotBlank()) return text.trimEnd()
    }
    return null
}

/** Builds the exact `cargo` invocation and environment used on-device. */
object CargoCommand {
    /** `cargo` runs via the system linker because it lives in `filesDir`. */
    fun argv(
        env: BuildEnvironment,
        libOnly: Boolean = false,
        release: Boolean? = null,
    ): List<String> = buildList {
        add("/system/bin/linker64")
        add(File(env.toolchain.prefix, "bin/cargo").absolutePath)
        add("build")
        if (release ?: BuildOptions.releaseBuild) add("--release")
        if (libOnly) add("--lib")
        add("--message-format=json")
        add("--target")
        add(env.triple)
        addAll(jobArgs())
    }

    /** Fetch dependencies only, so the build log can separate fetch from compile time. */
    fun fetchArgv(env: BuildEnvironment): List<String> = listOf(
        "/system/bin/linker64",
        File(env.toolchain.prefix, "bin/cargo").absolutePath,
        "fetch",
        "--target",
        env.triple,
    ) + jobArgs()

    private fun jobArgs(): List<String> =
        if (BuildOptions.jobs > 0) listOf("-j", BuildOptions.jobs.toString()) else emptyList()

    fun targetLinkerVar(triple: String): String =
        "CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER"

    fun environment(env: BuildEnvironment): Map<String, String> {
        val clangRes = File(env.toolchain.prefix, "lib/clang")
            .listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
        // The toolchain ships a CA bundle (Termux ca-certificates); tell cargo/openssl
        // to trust it so crates.io downloads verify (Android has no system CA for this).
        val caBundle = File(env.toolchain.prefix, "etc/tls/cert.pem")
        return buildMap {
            putAll(
                mapOf(
                    // Read by the nativeLibraryDir wrapper launchers.
                    "RUSTY_TOOLCHAIN_PREFIX" to env.toolchain.prefix.absolutePath,
                    "RUSTY_CLANG_TARGET" to env.clangTarget,
                    "RUSTY_TARGET_TRIPLE" to env.triple,
                    "RUSTY_NDK_SYSROOT" to env.toolchain.ndkSysroot.absolutePath,
                    "RUSTY_LLD_PATH" to File(env.wrapperDir, "librusty_lld.so").absolutePath,
                    "RUSTY_CLANG_RESOURCE_DIR" to (clangRes?.absolutePath ?: ""),
                    // Cargo -> rustc and rustc -> linker both go through our wrappers.
                    "RUSTC" to File(env.wrapperDir, "librusty_rustc.so").absolutePath,
                    // Cargo overwrites CARGO for rustc children with its own (not directly
                    // executable) path; the rustc wrapper redirects it to this cargo alias.
                    "CARGO" to File(env.wrapperDir, "cargo").absolutePath,
                    targetLinkerVar(env.triple) to File(env.wrapperDir, "librusty_linker.so").absolutePath,
                    "LD_LIBRARY_PATH" to File(env.toolchain.prefix, "lib").absolutePath,
                    "CARGO_HOME" to env.cargoHome.absolutePath,
                    "CARGO_TARGET_DIR" to env.targetDir.absolutePath,
                ),
            )
            if (env.captureFingerprint) {
                // Why did cargo consider a unit dirty (mtimes, features, rustc, profile)?
                put("CARGO_LOG", "cargo::core::compiler::fingerprint=trace")
            }
            if (caBundle.isFile) {
                put("SSL_CERT_FILE", caBundle.absolutePath)
                put("CARGO_HTTP_CAINFO", caBundle.absolutePath)
                put("GIT_SSL_CAINFO", caBundle.absolutePath)
            }
        }
    }
}

/** Accumulates compiled/fresh crate names from streaming cargo lines. */
internal class ArtifactCounter {
    private val compiled = LinkedHashSet<String>()
    private val fresh = LinkedHashSet<String>()
    private val dirty = LinkedHashSet<String>()
    private val compiledVersions = HashMap<String, String>()
    private val cdylibPaths = LinkedHashMap<String, String>()

    /** Forget artifact filenames from a previous cargo invocation (keep compile counts). */
    fun beginInvocation() {
        cdylibPaths.clear()
    }

    /** Parse one `compiler-artifact` JSON line (cargo's stdout). */
    fun addStdoutLine(line: String) {
        if (!line.contains("\"reason\":\"compiler-artifact\"")) return
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return
        val target = obj.optJSONObject("target")
        val raw = target?.optString("name").orEmpty()
        val name = normalizeCrate(raw) ?: return
        val version = packageVersion(obj.optString("package_id"))
        if (version.isNotEmpty()) compiledVersions.putIfAbsent(name, version)
        if (line.contains("\"fresh\":true")) fresh.add(name) else compiled.add(name)
        // Cargo reports the exact cdylib filename in `filenames`; use it instead of guessing
        // by crate name/directory timestamps.
        val kinds = target?.optJSONArray("kind")
        val isCdylib = kinds != null && (0 until kinds.length()).any { kinds.optString(it) == "cdylib" }
        val filenames = obj.optJSONArray("filenames") ?: return
        for (i in 0 until filenames.length()) {
            val path = filenames.optString(i)
            if (path.isNotEmpty() && path.endsWith(".so") && (isCdylib || path.contains(".so"))) {
                cdylibPaths[name] = path
            }
        }
    }

    /** Parse a human cargo line (stderr): `Compiling <name> v…`. */
    fun addStderrLine(line: String) {
        val (rawName, version) = compileNameAndVersion(line) ?: return
        val name = normalizeCrate(rawName) ?: return
        compiled.add(name)
        if (version != null) compiledVersions.putIfAbsent(name, version)
    }

    /** Collect (capped) fingerprint "dirty" reasons; these are never shown in the log. */
    fun addTraceLine(line: String) {
        if (dirty.size < MAX_DIRTY_REASONS && line.contains("dirty", ignoreCase = true)) {
            dirty.add(line.trim().take(400))
        }
    }

    /** `(target name, absolute filename)` pairs reported by cargo's JSON artifacts. */
    fun cdylibPaths(): List<Pair<String, String>> = cdylibPaths.toList()

    fun compiledCrates(): List<String> = compiled.toList()
    fun compiledCrateIds(): List<String> =
        compiled.map { n -> compiledVersions[n]?.let { "$n@$it" } ?: n }
    fun compiledCount(): Int = compiled.size
    fun freshCount(): Int = fresh.count { it !in compiled }
    fun dirtyReasons(): List<String> = dirty.toList()
}

/** The crate name (and `v…` version, if present) in a `Compiling <name> v…` line. */
internal fun compileNameAndVersion(line: String): Pair<String, String?>? {
    val marker = "Compiling "
    val idx = line.indexOf(marker)
    if (idx < 0) return null
    val tokens = line.substring(idx + marker.length).trim().split(Regex("\\s+"))
    val name = tokens.getOrNull(0)?.ifEmpty { null } ?: return null
    val version = tokens.getOrNull(1)
        ?.takeIf { it.startsWith("v") }
        ?.removePrefix("v")
        ?.takeIf { it.isNotEmpty() && it.first().isDigit() }
    return name to version
}

internal fun compileName(line: String): String? = compileNameAndVersion(line)?.first

/** Extract the crate version from cargo's `package_id` (e.g. `…/autocfg#1.4.0`). */
internal fun packageVersion(packageId: String): String {
    if (packageId.isEmpty()) return ""
    val at = packageId.lastIndexOf('@')
    if (at >= 0) return packageId.substring(at + 1).substringBefore('#').trim()
    val hash = packageId.lastIndexOf('#')
    if (hash >= 0) {
        val v = packageId.substring(hash + 1).substringBefore('@').trim()
        if (v.isNotEmpty() && v.first().isDigit()) return v
    }
    return ""
}

/**
 * Canonical crate key for counting: cargo prints package names with hyphens ("Compiling
 * cfg-if") but the JSON target name uses underscores ("cfg_if"), and the same crate can
 * appear as a host build-script unit and a target unit. Normalizing collapses those, so
 * "compiled" is a count of unique crates and the progress bar matches the denominator.
 * The synthetic `build-script-build` target is dropped.
 */
internal fun normalizeCrate(raw: String): String? {
    val name = raw.trim().replace('-', '_')
    if (name.isEmpty()) return null
    if (name == "build_script_build" || name.startsWith("build_script_build_")) return null
    return name
}

/** A log buffer that keeps only the tail, bounded to [max] characters. */
internal class BoundedLog(private val max: Int = MAX_LOG_BYTES) {
    private val sb = StringBuilder()
    val length: Int get() = sb.length

    fun append(line: String) {
        sb.append(line).append('\n')
        // Trim in one shot once we exceed 1.5x, so appends stay amortized O(1).
        if (sb.length > max + max / 2) sb.delete(0, sb.length - max)
    }

    override fun toString(): String = sb.toString()
}

/** Compiles a Cargo project on-device and returns diagnostics and the produced `.so`. */
class Builder(
    private val env: BuildEnvironment,
    private val runner: ProcessRunner = SystemProcessRunner,
) {
    private inner class BuildSink(private val onLine: ((String, String) -> Unit)? = null) {
        val counter = ArtifactCounter()
        private val diagnostics = ArrayList<Diagnostic>()
        private val stdout = BoundedLog()
        private val stderr = BoundedLog()
        private val crateMillis = LinkedHashMap<String, Long>()
        private var lastCompileName: String? = null
        private var lastCompileAt = 0L
        var invocationFailed = false

        fun beginInvocation() {
            invocationFailed = false
            counter.beginInvocation()
        }

        fun onStdout(line: String) {
            DiagnosticParser.parseLine(line)?.let {
                if (diagnostics.size < MAX_DIAGNOSTICS) diagnostics.add(it)
            }
            if (DiagnosticParser.isBuildFailure(line)) invocationFailed = true
            counter.addStdoutLine(line)
            val clean = cleanCargoStdoutLine(line) ?: return
            stdout.append(clean)
            onLine?.invoke("stdout", clean)
        }

        fun onStderr(line: String) {
            if (isFingerprintTrace(line)) {
                // Never retain trace output; keep only capped "dirty" reasons.
                counter.addTraceLine(line)
                return
            }
            counter.addStderrLine(line)
            compileName(line)?.let { name ->
                val now = System.currentTimeMillis()
                lastCompileName?.let { prev ->
                    if (lastCompileAt > 0) {
                        crateMillis[prev] = (crateMillis[prev] ?: 0L) + (now - lastCompileAt)
                    }
                }
                lastCompileName = name
                lastCompileAt = now
            }
            stderr.append(line)
            onLine?.invoke("stderr", line)
        }

        /** Log-only variants for the `cargo fetch` phase (not parsed as build diagnostics). */
        fun logStdout(line: String) {
            val clean = cleanCargoStdoutLine(line) ?: return
            stdout.append(clean)
            onLine?.invoke("stdout", clean)
        }
        fun logStderr(line: String) {
            if (!isFingerprintTrace(line)) {
                stderr.append(line)
                onLine?.invoke("stderr", line)
            }
        }

        fun diagnostics(): List<Diagnostic> = diagnostics.toList()
        fun crateMillis(): Map<String, Long> = LinkedHashMap(crateMillis)
        fun stdoutText(): String = stdout.toString()
        fun stderrText(): String = stderr.toString()
    }

    fun compile(
        crateDir: File,
        crateName: String? = null,
        onCompiling: ((Int) -> Unit)? = null,
        onLine: ((String, String) -> Unit)? = null,
        libOnly: Boolean = false,
        release: Boolean? = null,
    ): BuildResult {
        val hasLock = File(crateDir, "Cargo.lock").isFile
        val sink = BuildSink(onLine)
        var cargoMs = 0L

        val outputSink = object : OutputSink {
            override fun stdout(line: String) = sink.onStdout(line)
            override fun stderr(line: String) {
                sink.onStderr(line)
                onCompiling?.invoke(sink.counter.compiledCount())
            }
        }

        // 1. Prefer an offline build when a lockfile exists and the crates are already in
        //    the registry cache. No network is touched.
        if (hasLock) {
            val offlineStart = System.currentTimeMillis()
            val offlineExit = runCargo(crateDir, offline = true, outputSink, sink, libOnly, release)
            val offlineMs = System.currentTimeMillis() - offlineStart
            cargoMs += offlineMs
            if (Thread.currentThread().isInterrupted) {
                return buildResult(
                    success = false, so = null, diagnostics = emptyList(),
                    desc = "cancelled", exitCode = -1, sink = sink, cargoMs = cargoMs,
                )
            }
            val offlineDiags = sink.diagnostics()
            val offlineSo = findProducedLibrary(crateName, release, sink.counter)
            val offlineFailed = offlineExit != 0 || sink.invocationFailed
            if (!offlineFailed && offlineSo != null) {
                return buildResult(
                    success = true, so = offlineSo, diagnostics = offlineDiags,
                    desc = "offline compile ${offlineMs} ms", exitCode = offlineExit,
                    sink = sink, cargoMs = cargoMs,
                )
            }
            // A rustc compile error is real: report it and do NOT fall back to a network
            // build (that would just rebuild the same error online).
            if (offlineDiags.isNotEmpty()) {
                return buildResult(
                    success = false, so = offlineSo, diagnostics = offlineDiags,
                    desc = "offline compile ${offlineMs} ms (compile error)", exitCode = offlineExit,
                    sink = sink, cargoMs = cargoMs,
                )
            }
            // Otherwise the offline attempt failed for a resolution/download reason (a crate
            // is missing from the cache) — fall through to a network build.
        }

        // 2. Online build (needs the network).
        val fetchStart = System.currentTimeMillis()
        val fetchSink = object : OutputSink {
            override fun stdout(line: String) = sink.logStdout(line)
            override fun stderr(line: String) = sink.logStderr(line)
        }
        runner.run(CargoCommand.fetchArgv(env), CargoCommand.environment(env), crateDir, fetchSink)
        val fetchMs = System.currentTimeMillis() - fetchStart
        if (Thread.currentThread().isInterrupted) {
            return buildResult(
                success = false, so = null, diagnostics = emptyList(),
                desc = "cancelled", exitCode = -1, sink = sink, cargoMs = cargoMs,
            )
        }

        val buildStart = System.currentTimeMillis()
        val exit = runCargo(crateDir, offline = false, outputSink, sink, libOnly, release)
        val buildMs = System.currentTimeMillis() - buildStart
        cargoMs += buildMs
        if (Thread.currentThread().isInterrupted) {
            return buildResult(
                success = false, so = null, diagnostics = emptyList(),
                desc = "cancelled", exitCode = -1, sink = sink, cargoMs = cargoMs,
            )
        }

        val diagnostics = sink.diagnostics()
        val failed = exit != 0 || sink.invocationFailed
        val so = findProducedLibrary(crateName, release, sink.counter)
        val note = if (hasLock) " (offline needs network)" else " (first build downloads crates)"
        return buildResult(
            success = !failed && so != null, so = so, diagnostics = diagnostics,
            desc = "fetch ${fetchMs} ms, compile ${buildMs} ms$note", exitCode = exit,
            sink = sink, cargoMs = cargoMs,
        )
    }

    private fun runCargo(
        crateDir: File,
        offline: Boolean,
        outputSink: OutputSink,
        sink: BuildSink,
        libOnly: Boolean = false,
        release: Boolean? = null,
    ): Int {
        val argv = CargoCommand.argv(env, libOnly, release) + if (offline) listOf("--offline") else emptyList()
        sink.beginInvocation()
        return runner.run(argv, CargoCommand.environment(env), crateDir, outputSink)
    }

    private fun buildResult(
        success: Boolean,
        so: File?,
        diagnostics: List<Diagnostic>,
        desc: String,
        exitCode: Int?,
        sink: BuildSink,
        cargoMs: Long,
    ): BuildResult = BuildResult(
        success = success,
        sharedLibrary = so,
        diagnostics = diagnostics,
        output = logBody(sink),
        exitCode = exitCode,
        compiled = sink.counter.compiledCount(),
        fresh = sink.counter.freshCount(),
        compiledCrates = sink.counter.compiledCrates(),
        compiledCrateIds = sink.counter.compiledCrateIds(),
        cargoMs = cargoMs,
        crateMillis = sink.crateMillis(),
        fingerprintDirty = sink.counter.dirtyReasons(),
        phaseTiming = phaseLine(desc, sink),
    )

    /** `phase timing: …` summary, stored separately from the human-readable build log. */
    private fun phaseLine(desc: String, sink: BuildSink): String =
        "phase timing: $desc (crates compiled=${sink.counter.compiledCount()}, " +
            "fresh=${sink.counter.freshCount()})"

    /** Bounded human-readable cargo output (stdout cleaned of JSON records, then stderr). */
    private fun logBody(sink: BuildSink): String = buildString {
        append(sink.stdoutText())
        val stderrText = sink.stderrText()
        if (stderrText.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append(stderrText)
        }
    }

    /**
     * The produced `cdylib`. With a shared target dir, several projects' libraries
     * coexist, so match the expected crate name when known (falling back to the newest).
     */
    private fun findProducedLibrary(
        crateName: String?,
        release: Boolean? = null,
        counter: ArtifactCounter? = null,
    ): File? {
        val reported = counter?.cdylibPaths().orEmpty()
        val expected = crateName?.let { normalizeCrate(it) }
        val chosen = reported.lastOrNull { expected != null && it.first == expected }
            ?: reported.lastOrNull()
        if (chosen != null) {
            val artifact = File(chosen.second)
            if (artifact.isFile) return artifact
        }
        val profile = if (release ?: BuildOptions.releaseBuild) "release" else "debug"
        val libDir = File(env.targetDir, "${env.triple}/$profile")
        val libs = libDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("lib") && it.name.endsWith(".so") }
            ?: return null
        if (crateName != null) {
            libs.firstOrNull { it.name == "lib$crateName.so" }?.let { return it }
        }
        return libs.maxByOrNull { it.lastModified() }
    }
}

/**
 * Production [ProcessRunner]. Drains stdout/stderr on separate threads, handing each line
 * to the sink and retaining nothing itself, so memory stays bounded no matter how much a
 * build logs.
 */
object SystemProcessRunner : ProcessRunner {
    override fun run(
        argv: List<String>,
        env: Map<String, String>,
        workingDir: File,
        sink: OutputSink,
    ): Int {
        if (Thread.currentThread().isInterrupted) return -1
        val pb = ProcessBuilder(argv).directory(workingDir).redirectErrorStream(false)
        pb.environment().putAll(env)
        val process = pb.start()

        val outThread = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { sink.stdout(it) } }
        }
        val errThread = Thread {
            runCatching { process.errorStream.bufferedReader().forEachLine { sink.stderr(it) } }
        }
        outThread.start()
        errThread.start()
        var interrupted = false
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            // Cancellation: kill cargo and unblock the drain threads.
            interrupted = true
            runCatching { process.destroyForcibly() }
            -1
        } finally {
            runCatching { outThread.join(1000) }
            runCatching { errThread.join(1000) }
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
        // Preserve the interrupt after the drain joins (join throws and clears it), so
        // callers abort the remaining offline/online phases instead of continuing to build.
        if (interrupted) Thread.currentThread().interrupt()
        return exit
    }
}
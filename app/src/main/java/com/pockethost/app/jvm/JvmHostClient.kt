package com.pockethost.app.jvm

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Main-process side of the Minecraft JVM, which lives in the ":jvm" process
 * ([JvmHostService]). Same calls as [InProcessServer], answered over binder.
 *
 * Life cycle: every [start] runs in a FRESH :jvm process (an old one is
 * stopped politely and ended first), and [shutdownProcess] ends the process
 * after a stop. HotSpot is one-per-process and a stopped Paper leaves its
 * thread parked in native code, so this is what makes Stop -> Start work
 * without restarting the app.
 *
 * Queries answer "not running" while no :jvm process is bound.
 */
object JvmHostClient {

    private const val TAG = "JvmHostClient"
    private const val BIND_TIMEOUT_MS = 15_000L

    @Volatile private var host: IJvmHost? = null
    @Volatile private var hostPid: Int = -1
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var appContext: Context? = null
    /** Server started in the current :jvm process (kept for after-death checks). */
    @Volatile var lastServerId: String? = null
        private set

    /**
     * Bumped on every [start]. Kept here, not in the :jvm process: that one
     * counts from zero again in each fresh process and is gone after a crash.
     * Liveness polls compare it to tell their own boot from a newer one.
     */
    @Volatile var generation: Long = 0L
        private set

    private val bindLock = Any()

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(TAG, "jvm process died (pid $hostPid)")
        // Unbind so Android does not recreate the dead service on its own.
        dropBinding()
    }

    private fun processName(context: Context) = context.packageName + ":jvm"

    /** pid of a running :jvm process of this app, or -1. */
    private fun findJvmPid(context: Context): Int = try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.runningAppProcesses?.firstOrNull { it.processName == processName(context) }?.pid ?: -1
    } catch (_: Exception) {
        -1
    }

    /** Binds (starting the :jvm process if needed). Never call on the main thread. */
    private fun bind(context: Context): IJvmHost? {
        host?.let { return it }
        check(Looper.myLooper() != Looper.getMainLooper()) { "JvmHostClient.bind on main thread" }
        val app = context.applicationContext
        appContext = app
        val latch = CountDownLatch(1)
        synchronized(bindLock) {
            host?.let { return it }
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    try {
                        val h = IJvmHost.Stub.asInterface(binder)
                        binder?.linkToDeath(deathRecipient, 0)
                        hostPid = try { h.pid() } catch (_: Exception) { -1 }
                        host = h
                        Log.i(TAG, "jvm host connected, pid $hostPid")
                    } catch (e: Exception) {
                        Log.e(TAG, "connect failed", e)
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    Log.w(TAG, "jvm host disconnected")
                    host = null
                }
            }
            val ok = try {
                app.bindService(
                    Intent(app, JvmHostService::class.java), conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
                )
            } catch (e: Exception) {
                Log.e(TAG, "bindService failed", e)
                false
            }
            if (!ok) {
                try { app.unbindService(conn) } catch (_: Exception) {}
                return null
            }
            connection = conn
        }
        latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        return host
    }

    private fun dropBinding() {
        val conn = connection
        val h = host
        connection = null
        host = null
        hostPid = -1
        try { h?.asBinder()?.unlinkToDeath(deathRecipient, 0) } catch (_: Exception) {}
        if (conn != null) {
            try { appContext?.unbindService(conn) } catch (_: Exception) {}
        }
    }

    /** /proc/<pid>/cmdline still names our :jvm process (guards against pid reuse). */
    private fun isOurJvmProcess(context: Context, pid: Int): Boolean = try {
        File("/proc/$pid/cmdline").readText().trimEnd('\u0000').startsWith(processName(context))
    } catch (_: Exception) {
        false
    }

    /**
     * Ends the :jvm process. With [graceful], a server still running there is
     * stopped first (world saved, up to 60 s). Waits until the process is gone.
     * Call off the main thread.
     */
    fun shutdownProcess(context: Context, graceful: Boolean = true) {
        val app = context.applicationContext
        var pid = hostPid.takeIf { it > 0 } ?: findJvmPid(app)
        if (pid <= 0 && host == null) return
        if (graceful) {
            // An orphan from a previous app process: attach to it to stop politely.
            val h = host ?: bind(app)
            try {
                if (h != null && h.isRunning(null)) {
                    val id = h.serverId()
                    Log.i(TAG, "stopping $id before ending the jvm process")
                    if (id != null) {
                        h.requestStop(id)
                        h.stop(id, null)
                    }
                    h.awaitStop(60_000)
                    h.awaitSaved(90_000)
                }
            } catch (e: Exception) {
                Log.w(TAG, "graceful stop before shutdown failed", e)
            }
            if (pid <= 0) pid = hostPid
        }
        dropBinding()
        if (pid > 0 && isOurJvmProcess(app, pid)) {
            Process.killProcess(pid)
            val t0 = System.currentTimeMillis()
            while (File("/proc/$pid").exists() && System.currentTimeMillis() - t0 < 5_000) {
                try { Thread.sleep(100) } catch (_: InterruptedException) { break }
            }
            Log.i(TAG, "jvm process $pid ended")
        }
        lastServerId = null
    }

    /**
     * Starts the server in a fresh :jvm process. Blocks while the JVM boots
     * the server thread (call off the main thread).
     */
    fun start(
        context: Context,
        id: String,
        serverJar: File,
        workDir: File,
        maxMemoryMB: Int,
        minMemoryMB: Int,
        userArgs: List<String>,
        minecraftVersion: String?,
        log: (String) -> Unit,
        serverPort: Int,
        javaPath: String?
    ): InProcessServer.StartResult {
        // One start per process: a used JVM cannot host another server.
        shutdownProcess(context, graceful = true)
        val h = bind(context)
        if (h == null) {
            log("ERROR: could not start the Java process (:jvm) - restart the app and try again.")
            return InProcessServer.StartResult.FAILED_DEFINITIVE
        }
        lastServerId = id
        generation++
        val result = try {
            InProcessServer.StartResult.values()[
                h.start(
                    id, serverJar.absolutePath, workDir.absolutePath, maxMemoryMB, minMemoryMB,
                    userArgs, minecraftVersion, serverPort, javaPath
                )
            ]
        } catch (e: Exception) {
            Log.e(TAG, "remote start failed", e)
            log("Java process failed during start (${e.message}).")
            InProcessServer.StartResult.FAILED_DEFINITIVE
        }
        if (result != InProcessServer.StartResult.STARTED &&
            result != InProcessServer.StartResult.ALREADY_RUNNING
        ) {
            // Leave nothing half-initialised behind for the next start.
            shutdownProcess(context, graceful = false)
        }
        return result
    }

    /**
     * Resident memory of the :jvm process in MB while it hosts [id], else -1.
     * The whole server: Java heap plus metaspace, code cache and native memory.
     */
    fun residentMemoryMb(id: String): Long {
        val pid = hostPid
        if (pid <= 0 || !owns(id)) return -1
        return try {
            val line = File("/proc/$pid/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
                ?: return -1
            line.substringAfter(':').trim().substringBefore(' ').toLong() / 1024
        } catch (_: Exception) {
            -1
        }
    }

    /** True when [id] (or, with null, any server) is the one hosted here. */
    fun owns(id: String?): Boolean = host != null && (id == null || lastServerId == id)

    private inline fun <T> call(default: T, block: (IJvmHost) -> T): T {
        val h = host ?: return default
        return try {
            block(h)
        } catch (e: Exception) {
            Log.w(TAG, "binder call failed", e)
            default
        }
    }

    fun isRunning(id: String? = null): Boolean = call(false) { it.isRunning(id) }
    fun serverId(): String? = call(null) { it.serverId() }
    fun sendInput(id: String, data: String): Boolean = call(false) { it.sendInput(id, data) }
    fun sendRaw(id: String, bytes: ByteArray): Boolean = call(false) { it.sendRaw(id, bytes) }
    fun stop(id: String, workDir: File? = null): Boolean = call(false) { it.stop(id, workDir?.absolutePath) }
    fun requestStop(id: String): Boolean = call(false) { it.requestStop(id) }
    fun awaitStop(timeoutMs: Long): Boolean = call(true) { it.awaitStop(timeoutMs) }
    fun awaitSaved(timeoutMs: Long): Boolean = call(true) { it.awaitSaved(timeoutMs) }
    fun isWorkerAlive(): Boolean = call(false) { it.isWorkerAlive() }
    fun describeFacts(): String = call("jvm process not running") { it.describeFacts() }
    fun lastError(): String = call("") { it.lastError() }
}

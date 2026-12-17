package com.pockethost.app.jvm

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.pockethost.app.embedded.EmbeddedProcessManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hosts the Minecraft JVM in its own process (android:process=":jvm").
 *
 * HotSpot can be created only once per process and a stopped Paper leaves
 * its main thread parked in native code, so a second server never starts in
 * the same process. With the JVM here, the main process simply ends this
 * process after a stop and the next Start gets a clean one (see
 * [JvmHostClient]). A native JVM crash also takes down only this process,
 * not the app.
 */
class JvmHostService : Service() {

    private val binder = object : IJvmHost.Stub() {
        override fun pid(): Int = Process.myPid()

        override fun start(
            id: String,
            jarPath: String,
            workDir: String,
            maxMemoryMB: Int,
            minMemoryMB: Int,
            userArgs: MutableList<String>?,
            minecraftVersion: String?,
            serverPort: Int,
            javaPath: String?
        ): Int {
            val dir = File(workDir)
            val result = try {
                InProcessServer.start(
                    this@JvmHostService, id, File(jarPath), dir,
                    maxMemoryMB, minMemoryMB, userArgs ?: emptyList(), minecraftVersion,
                    { msg -> log(dir, msg) },
                    serverPort, javaPath
                )
            } catch (e: Throwable) {
                Log.e(TAG, "start failed", e)
                log(dir, "In-process start failed (${e.message})")
                InProcessServer.StartResult.FAILED_RETRYABLE
            }
            return result.ordinal
        }

        override fun isRunning(id: String?): Boolean = InProcessServer.isRunning(id)
        override fun serverId(): String? = InProcessServer.serverId
        override fun sendInput(id: String, data: String): Boolean = InProcessServer.sendInput(id, data)
        override fun sendRaw(id: String, bytes: ByteArray): Boolean = InProcessServer.sendRaw(id, bytes)
        override fun stop(id: String, workDir: String?): Boolean =
            InProcessServer.stop(id, workDir?.let { File(it) })
        override fun requestStop(id: String): Boolean = InProcessServer.requestStop(id)
        override fun awaitStop(timeoutMs: Long): Boolean = InProcessServer.awaitStop(timeoutMs)
        override fun awaitSaved(timeoutMs: Long): Boolean = InProcessServer.awaitSaved(timeoutMs)
        override fun isWorkerAlive(): Boolean = InProcessServer.isWorkerAlive()
        override fun describeFacts(): String = InProcessServer.describeFacts()
        override fun lastError(): String = try { PocketJvm.lastError() } catch (_: Throwable) { "" }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /**
     * The main process unbound: normally after a clean stop (then nothing runs
     * and the process ends right away). If it died while a server was running,
     * stop the server politely first so the world is saved, then end.
     */
    override fun onDestroy() {
        super.onDestroy()
        val running = try { InProcessServer.isRunning() } catch (_: Throwable) { false }
        if (!running) {
            Process.killProcess(Process.myPid())
            return
        }
        Thread({
            try {
                val id = InProcessServer.serverId
                Log.w(TAG, "client gone while $id runs - stopping it before exit")
                if (id != null) {
                    InProcessServer.requestStop(id)
                    InProcessServer.stop(id)
                }
                InProcessServer.awaitStop(45_000)
                InProcessServer.awaitSaved(60_000)
            } catch (e: Throwable) {
                Log.e(TAG, "orphan stop failed", e)
            } finally {
                Process.killProcess(Process.myPid())
            }
        }, "jvm-host-exit").start()
    }

    private fun log(dir: File, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        EmbeddedProcessManager.appendLogToDir(dir, "[$ts] $message\n")
    }

    private companion object {
        const val TAG = "JvmHostService"
    }
}

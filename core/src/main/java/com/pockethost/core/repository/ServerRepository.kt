package com.pockethost.core.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerStatus
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.dataStore by preferencesDataStore(name = "pockethost_servers")
private val SERVERS_KEY = stringPreferencesKey("servers_json")
private val gson = Gson()

class ServerRepository(private val context: Context) {
    private val servers = MutableStateFlow<Map<String, Server>>(emptyMap())
    // H6: SupervisorJob so one failed persist does not kill the whole scope + close() for cancellation.
    private val repoJob = SupervisorJob()
    private val scope = CoroutineScope(repoJob + Dispatchers.IO)

    // Completed once the persisted list is in [servers] (or loading failed).
    // Every write waits for it: otherwise a server created / status updated
    // right after process start is overwritten when the async load lands,
    // and the following persist() drops it from disk for good.
    private val loaded = CompletableDeferred<Unit>()

    // Serializes persist(): each call snapshots the CURRENT map under the
    // lock, so an older snapshot can never be written after a newer one.
    private val persistLock = Mutex()

    /** Cancel the repository background tasks (call when the owner is destroyed). */
    fun close() {
        try { scope.cancel() } catch (_: Exception) {}
    }

    /** Alias for close() - scope cancellation. */
    fun cancel() = close()

    init {
        // Load persisted servers async with sanitization for Pure Termux
        scope.launch {
            try {
                val json = context.dataStore.data.map { it[SERVERS_KEY] }.first()
                if (!json.isNullOrEmpty()) {
                    val type = object : TypeToken<List<Server>>() {}.type
                    val list: List<Server> = gson.fromJson(json, type) ?: emptyList()
                    val sanitized = mutableMapOf<String, Server>()
                    var removedLegacy = 0
                    for (raw in list) {
                        try {
                            // Gson may set non-null fields to null via reflection (Samsung)
                            val rawWd: String? = try { raw.workDirUri } catch (_: Exception) { null }
                            val rawWorking: String? = try { raw.workingDirectory } catch (_: Exception) { null }
                            val rawDisplay: String? = try { raw.displayPath } catch (_: Exception) { null }
                            val rawTermux: String? = try { raw.termuxPath } catch (_: Exception) { null }
                            val rawName: String? = try { raw.name } catch (_: Exception) { null }
                            val rawPort: Int? = try { raw.port } catch (_: Exception) { null }
                            if (rawName.isNullOrEmpty()) { removedLegacy++; continue }
                            if (rawPort == null || rawPort !in 1..65535) { removedLegacy++; continue }
                            val wd = (rawWd?.takeIf { it.isNotEmpty() } ?: rawWorking ?: "").trim()
                            // Built-in terminal: accepts embedded://, content:// (legacy SAF) and
                            // internal /data/... paths. Empty ones are dropped.
                            if (wd.isEmpty()) {
                                removedLegacy++
                                continue
                            }
                            // Built-in terminal: canonical format embedded://<id>.
                            // Legacy content:// and absolute internal paths accepted as-is
                            // (launch still goes through EmbeddedPaths.resolveWorkDir),
                            // unknown schemes are migrated to embedded to avoid losing the server.
                            var normalizedWd = wd
                            val isEmbedded = wd.startsWith("embedded://")
                            val isSaf = wd.startsWith("content://")
                            val isFileScheme = wd.startsWith("file://")
                            val isAbsPath = wd.startsWith("/")
                            if (!isEmbedded && !isSaf && !isFileScheme && !isAbsPath) {
                                normalizedWd = "embedded://${raw.id}"
                            }
                            // Servers run inside the app process (in-process JVM or its
                            // child shells), so in a freshly started process none of
                            // them can be alive: a saved RUNNING/STARTING/STOPPING is a
                            // leftover of a killed process (app update, low memory).
                            val rawStatus: ServerStatus? = try { raw.status } catch (_: Exception) { null }
                            val status = when (rawStatus) {
                                ServerStatus.RUNNING, ServerStatus.STARTING, ServerStatus.STOPPING, null -> ServerStatus.STOPPED
                                else -> rawStatus
                            }
                            val safe = raw.copy(
                                workingDirectory = normalizedWd,
                                workDirUri = normalizedWd,
                                displayPath = rawDisplay ?: "",
                                termuxPath = rawTermux ?: "",
                                status = status
                            )
                            // If permission lost, keep but will be ERROR on start; don't filter now
                            sanitized[safe.id] = safe
                        } catch (_: Exception) {
                            removedLegacy++
                        }
                    }
                    if (removedLegacy > 0) {
                        android.util.Log.w("ServerRepository", "Removed $removedLegacy invalid servers")
                        // Persist cleaned list to avoid future crashes
                        try {
                            val cleanedJson = gson.toJson(sanitized.values.toList())
                            context.dataStore.edit { it[SERVERS_KEY] = cleanedJson }
                        } catch (e: Exception) {
                            android.util.Log.w("ServerRepository", "Saving cleaned list failed", e)
                        }
                        // Notify user on main thread
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            try {
                                android.widget.Toast.makeText(context, "Removed $removedLegacy corrupted servers", android.widget.Toast.LENGTH_LONG).show()
                            } catch (_: Exception) {}
                        }
                    }
                    // Merge, never overwrite: entries written in memory meanwhile win.
                    servers.update { current -> sanitized + current }
                }
            } catch (e: Exception) {
                android.util.Log.e("ServerRepository", "Load failed, clearing", e)
                // Corrupted JSON -> clear
                try { context.dataStore.edit { it.remove(SERVERS_KEY) } } catch (_: Exception) {}
            } finally {
                loaded.complete(Unit)
            }
        }
    }

    private suspend fun persist() {
        persistLock.withLock {
            try {
                val json = gson.toJson(servers.value.values.toList())
                context.dataStore.edit { it[SERVERS_KEY] = json }
            } catch (e: Exception) {
                // Not fatal for the session (state stays in memory), but the
                // change is lost on restart - leave a trace for bug reports.
                android.util.Log.e("ServerRepository", "Saving servers failed", e)
            }
        }
    }

    fun getAllServers(): Flow<List<Server>> = servers.map { it.values.toList() }

    fun getServer(id: String): Flow<Server?> = servers.map { it[id] }

    suspend fun createServer(server: Server) {
        loaded.await()
        servers.update { it + (server.id to server) }
        persist()
    }

    suspend fun updateServer(server: Server) {
        loaded.await()
        servers.update { it + (server.id to server) }
        persist()
    }

    suspend fun deleteServer(id: String) {
        loaded.await()
        servers.update { it - id }
        persist()
    }

    suspend fun updateServerStatus(id: String, status: ServerStatus) {
        loaded.await()
        var changed = false
        // Atomic read-modify-write: concurrent status/exec-id updates from the
        // service and UI no longer lose each other's fields.
        servers.update { map ->
            val server = map[id] ?: return@update map
            changed = true
            map + (id to server.copy(
                status = status,
                lastStarted = if (startsNewRun(server.status, status)) System.currentTimeMillis() else server.lastStarted
            ))
        }
        if (changed) persist()
    }

    suspend fun updateTermuxExecutionId(id: String, executionId: Int?) {
        loaded.await()
        var changed = false
        servers.update { map ->
            val server = map[id] ?: return@update map
            changed = true
            map + (id to server.copy(termuxExecutionId = executionId))
        }
        if (changed) persist()
    }

    fun getRunningServers(): Flow<List<Server>> = servers.map { map ->
        map.values.filter { it.status == ServerStatus.RUNNING }
    }

    suspend fun getByIdOnce(id: String): Server? {
        // Before the first load this returned null for an existing server
        // (e.g. a service restarted by the system right after process start).
        loaded.await()
        return servers.value[id]
    }

    suspend fun clearAll() {
        loaded.await()
        servers.value = emptyMap()
        try { context.dataStore.edit { it.remove(SERVERS_KEY) } } catch (_: Exception) {}
    }

    companion object {
        /**
         * A run starts when the server leaves stopped/error for starting or
         * running. Repeating RUNNING (status reconcile on app start) or
         * STARTING -> RUNNING keeps the original start time, so uptime does
         * not jump back to "just now".
         */
        fun startsNewRun(old: ServerStatus, new: ServerStatus): Boolean {
            val active = setOf(ServerStatus.STARTING, ServerStatus.RUNNING)
            return new in active && old !in active
        }
    }
}

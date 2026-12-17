package com.pockethost.core.model

import java.util.UUID

data class Server(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: ServerType,
    val port: Int,
    val workingDirectory: String = "", // legacy alias, use workDirUri
    val workDirUri: String = "",
    val displayPath: String = "",
    val termuxPath: String = "",
    val status: ServerStatus = ServerStatus.STOPPED,
    val autoStart: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastStarted: Long? = null,
    val config: ServerConfig = ServerConfig(),
    val termuxExecutionId: Int? = null
) {
    // Compatibility: if workDirUri empty, fallback to workingDirectory; handle Gson null via reflection
    val effectiveWorkDirUri: String get() = try {
        val wd = try { workDirUri } catch (_: Exception) { null }
        val legacy = try { workingDirectory } catch (_: Exception) { null }
        (wd?.takeIf { it.isNotEmpty() } ?: legacy ?: "")
    } catch (_: Exception) { "" }
}

enum class ServerType {
    MINECRAFT,
    UBUNTU_SERVER
}

enum class ServerStatus {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR
}

data class ServerConfig(
    val environment: Map<String, String> = emptyMap(),
    val startCommand: String = "",
    val stopCommand: String = "",
    val maxMemory: Int = 1024,
    val minMemory: Int = 512,
    val javaArgs: List<String> = emptyList(),
    val customArgs: Map<String, String> = emptyMap(),
    // Minecraft specific
    val minecraftVersion: String? = null,
    val minecraftLoader: MinecraftLoader? = null,
    val loaderVersion: String? = null,
    // Nullable for Gson compatibility with old saves (missing field -> null -> default).
    // onlineMode: null -> true (Mojang license check enabled).
    // false = cracked: players without a license may join.
    val onlineMode: Boolean? = null,
    // viewDistance: null -> 10 (server default). Range 2..32.
    val viewDistance: Int? = null,
    // Minecraft EULA: true only after the owner ticked "I agree" (create
    // screen or start dialog). null on servers saved before this field -
    // those start only when their eula.txt already says eula=true.
    val eulaAccepted: Boolean? = null,
    // Schedule (null/0 = off). Applied while the server runs.
    val autoBackupHours: Int? = null,
    val autoRestartHours: Int? = null,
    // Start again after an unexpected stop (max 3 times in 10 minutes).
    val restartOnCrash: Boolean? = null,
    // Notification when the server stops without Stop being pressed. null -> on.
    val crashAlerts: Boolean? = null,
    // How many backups to keep. null -> 5.
    val backupsToKeep: Int? = null
) {
    val effectiveCrashAlerts: Boolean get() = crashAlerts ?: true
    val effectiveBackupsToKeep: Int get() = (backupsToKeep ?: 5).coerceIn(1, 50)
    val effectiveOnlineMode: Boolean get() = onlineMode ?: true
    val effectiveViewDistance: Int get() = (viewDistance ?: 10).coerceIn(2, 32)
}

enum class MinecraftLoader {
    VANILLA,
    FORGE,
    FABRIC,
    NEOFORGE,
    PAPER,
    SPIGOT,
    BUKKIT,
    PURPUR
}

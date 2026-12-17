package com.pockethost.app.util

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.embedded.EmbeddedPaths
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerType
import com.pockethost.core.repository.ServerRepository
import com.pockethost.plugins.minecraft.MinecraftServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Minecraft EULA consent before Start.
 *
 * Mojang requires the server owner to accept the EULA; the app never sets
 * eula=true on its own. Servers made on the create screen already carry the
 * owner's "I agree". This covers the rest (older saves, eula.txt reset):
 * one dialog with the EULA link, "I agree" records consent and then starts.
 */
object EulaPrompt {

    /**
     * Calls [onReady] right away when [server] may start; otherwise asks
     * first and calls it only after "I agree" was recorded.
     */
    fun startWithConsent(
        activity: AppCompatActivity,
        server: Server,
        repository: ServerRepository,
        onReady: () -> Unit
    ) {
        if (server.type != ServerType.MINECRAFT || server.config.eulaAccepted == true) {
            onReady()
            return
        }
        activity.lifecycleScope.launch {
            val onDisk = withContext(Dispatchers.IO) {
                try {
                    val dir = EmbeddedPaths.resolveWorkDir(
                        activity, server.id,
                        server.effectiveWorkDirUri.ifEmpty { server.workingDirectory }
                    )
                    MinecraftServerManager.isEulaAcceptedOnDisk(dir)
                } catch (_: Exception) {
                    false
                }
            }
            // eula.txt already says true: the owner set it (or agreed earlier).
            if (onDisk) {
                onReady()
                return@launch
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            AlertDialog.Builder(activity)
                .setTitle("Minecraft EULA")
                .setMessage(
                    "To run a Minecraft server you must accept the Minecraft End User License Agreement " +
                        "(${MinecraftServerManager.EULA_URL}).\n\n" +
                        "Do you agree to the Minecraft EULA?"
                )
                .setPositiveButton("I agree") { _, _ ->
                    activity.lifecycleScope.launch {
                        try {
                            // Latest copy, so a status written meanwhile is kept.
                            val latest = repository.getByIdOnce(server.id) ?: server
                            repository.updateServer(
                                latest.copy(config = latest.config.copy(eulaAccepted = true))
                            )
                        } catch (_: Exception) {
                        }
                        onReady()
                    }
                }
                .setNeutralButton("Read") { _, _ ->
                    try {
                        activity.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(MinecraftServerManager.EULA_URL))
                        )
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}

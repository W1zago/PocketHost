package com.pockethost.app.util

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.embedded.EmbeddedProcessManager
import com.pockethost.core.model.Server
import kotlinx.coroutines.launch

/** Online players + op/kick/ban/whitelist without typing console commands. */
object PlayersDialog {

    private val PLAYER_ACTIONS = listOf(
        "Make operator" to "op",
        "Remove operator" to "deop",
        "Kick" to "kick",
        "Ban" to "ban",
        "Add to whitelist" to "whitelist add"
    )
    private val NAME_ACTIONS = PLAYER_ACTIONS + listOf(
        "Unban (pardon)" to "pardon",
        "Remove from whitelist" to "whitelist remove"
    )

    fun show(activity: AppCompatActivity, server: Server) {
        if (server.type != com.pockethost.core.model.ServerType.MINECRAFT) {
            Toast.makeText(activity, "Players are for Minecraft servers", Toast.LENGTH_SHORT).show()
            return
        }
        if (!EmbeddedProcessManager.isRunning(server.id)) {
            Toast.makeText(activity, "Start the server to manage players", Toast.LENGTH_LONG).show()
            return
        }
        val loading = AlertDialog.Builder(activity)
            .setTitle("Players")
            .setMessage("Asking the server...")
            .setNegativeButton("Close", null)
            .show()
        activity.lifecycleScope.launch {
            val dir = BackupRunner.workDir(activity, server)
            val list = PlayerManager.queryOnline(server.id, dir)
            loading.dismiss()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val names = list?.names ?: emptyList()
            val title = if (list == null) "Players (no answer from the server)"
            else "Players online: ${list.online}/${list.max}"
            val builder = AlertDialog.Builder(activity).setTitle(title)
            if (names.isEmpty()) {
                builder.setMessage(if (list == null) "The server did not answer `list`. Is it fully started?" else "Nobody is online.")
            } else {
                builder.setItems(names.toTypedArray()) { _, which -> pickAction(activity, server, names[which], PLAYER_ACTIONS) }
            }
            builder
                .setPositiveButton("By name…") { _, _ -> askName(activity, server) }
                .setNeutralButton("Refresh") { _, _ -> show(activity, server) }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun askName(activity: AppCompatActivity, server: Server) {
        val input = EditText(activity).apply { hint = "Player name" }
        AlertDialog.Builder(activity)
            .setTitle("Player by name")
            .setView(input)
            .setPositiveButton("Next") { _, _ ->
                val name = input.text.toString().trim()
                if (!PlayerManager.isValidName(name)) {
                    Toast.makeText(activity, "Invalid player name", Toast.LENGTH_SHORT).show()
                } else {
                    pickAction(activity, server, name, NAME_ACTIONS)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickAction(activity: AppCompatActivity, server: Server, name: String, actions: List<Pair<String, String>>) {
        AlertDialog.Builder(activity)
            .setTitle(name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                val (label, cmd) = actions[which]
                val ok = PlayerManager.command(server.id, cmd, name)
                Toast.makeText(
                    activity,
                    if (ok) "$label: $name - sent (see console)" else "Could not send - is the server running?",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

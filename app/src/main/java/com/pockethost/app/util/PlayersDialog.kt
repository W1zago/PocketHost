package com.pockethost.app.util

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.R
import com.pockethost.app.embedded.EmbeddedProcessManager
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerType
import kotlinx.coroutines.launch

/** Online players + op/kick/ban/whitelist without typing console commands. */
object PlayersDialog {

    /** (label, console command) for a player picked from the online list. */
    private val PLAYER_ACTIONS = listOf(
        R.string.player_op to "op",
        R.string.player_deop to "deop",
        R.string.player_kick to "kick",
        R.string.player_ban to "ban",
        R.string.player_whitelist_add to "whitelist add"
    )

    /** By name the player may be offline, so unban / unlist make sense too. */
    private val NAME_ACTIONS = PLAYER_ACTIONS + listOf(
        R.string.player_pardon to "pardon",
        R.string.player_whitelist_remove to "whitelist remove"
    )

    fun show(activity: AppCompatActivity, server: Server) {
        if (server.type != ServerType.MINECRAFT) {
            Toast.makeText(activity, R.string.players_only_minecraft, Toast.LENGTH_SHORT).show()
            return
        }
        if (!EmbeddedProcessManager.isRunning(server.id)) {
            Toast.makeText(activity, R.string.players_start_first, Toast.LENGTH_LONG).show()
            return
        }
        val loading = AlertDialog.Builder(activity)
            .setTitle(R.string.players_title)
            .setMessage(R.string.players_asking)
            .setNegativeButton(R.string.close, null)
            .show()
        activity.lifecycleScope.launch {
            val dir = BackupRunner.workDir(activity, server)
            val list = PlayerManager.queryOnline(server.id, dir)
            loading.dismiss()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val names = list?.names ?: emptyList()
            val title = if (list == null) activity.getString(R.string.players_no_answer_title)
            else activity.getString(R.string.players_online_title, list.online, list.max)
            val builder = AlertDialog.Builder(activity).setTitle(title)
            if (names.isEmpty()) {
                builder.setMessage(if (list == null) R.string.players_no_answer else R.string.players_nobody)
            } else {
                builder.setItems(names.toTypedArray()) { _, which -> pickAction(activity, server, names[which], PLAYER_ACTIONS) }
            }
            builder
                .setPositiveButton(R.string.players_by_name) { _, _ -> askName(activity, server) }
                .setNeutralButton(R.string.players_refresh) { _, _ -> show(activity, server) }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    private fun askName(activity: AppCompatActivity, server: Server) {
        val input = EditText(activity).apply { setHint(R.string.players_name_hint) }
        AlertDialog.Builder(activity)
            .setTitle(R.string.players_name_title)
            .setView(input)
            .setPositiveButton(R.string.players_next) { _, _ ->
                val name = input.text.toString().trim()
                if (!PlayerManager.isValidName(name)) {
                    Toast.makeText(activity, R.string.players_invalid_name, Toast.LENGTH_SHORT).show()
                } else {
                    pickAction(activity, server, name, NAME_ACTIONS)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickAction(activity: AppCompatActivity, server: Server, name: String, actions: List<Pair<Int, String>>) {
        AlertDialog.Builder(activity)
            .setTitle(name)
            .setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, which ->
                val (labelRes, cmd) = actions[which]
                val ok = PlayerManager.command(server.id, cmd, name)
                Toast.makeText(
                    activity,
                    if (ok) activity.getString(R.string.players_sent, activity.getString(labelRes), name)
                    else activity.getString(R.string.players_send_failed),
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

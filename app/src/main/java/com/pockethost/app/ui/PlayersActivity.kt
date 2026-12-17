package com.pockethost.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pockethost.app.PocketHostApplication
import com.pockethost.app.R
import com.pockethost.app.databinding.ActivityPlayersBinding
import com.pockethost.app.embedded.EmbeddedProcessManager
import com.pockethost.app.util.BackupRunner
import com.pockethost.app.util.PlayerManager
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Players of a Minecraft server: who is online, operators, banned players and
 * the whitelist (read from the server's own json files, so they show even when
 * it is stopped). Changes go through console commands, so they need a running
 * server; only the whitelist switch also works offline (server.properties).
 */
class PlayersActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ID = "server_id"
        fun intent(context: Context, serverId: String): Intent =
            Intent(context, PlayersActivity::class.java).putExtra(EXTRA_ID, serverId)
    }

    private enum class Action(val labelRes: Int, val command: String, val confirm: Boolean = false) {
        OP(R.string.player_op, "op"),
        DEOP(R.string.player_deop, "deop"),
        KICK(R.string.player_kick, "kick"),
        BAN(R.string.player_ban, "ban", confirm = true),
        PARDON(R.string.player_pardon, "pardon"),
        WL_ADD(R.string.player_whitelist_add, "whitelist add"),
        WL_REMOVE(R.string.player_whitelist_remove, "whitelist remove")
    }

    private lateinit var binding: ActivityPlayersBinding
    private lateinit var serverId: String
    private var server: Server? = null
    private var workDir: File? = null
    private var online: PlayerManager.OnlineList? = null
    private var onlineAsked = false
    private var roster = PlayerManager.Roster(emptyList(), emptyList(), emptyList(), false)
    private var switchProgrammatic = false

    private val repository by lazy {
        runCatching { PocketHostApplication.serverRepository }
            .getOrElse { com.pockethost.core.repository.ServerRepository(this) }
    }

    private val running: Boolean
        get() = server?.status == ServerStatus.RUNNING && EmbeddedProcessManager.isRunning(serverId)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        serverId = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.players_title)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.btnNameActions.setOnClickListener { actOnTypedName() }
        binding.etName.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { actOnTypedName(); true } else false
        }
        binding.swWhitelist.setOnCheckedChangeListener { _, checked ->
            if (!switchProgrammatic) setWhitelist(checked)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.getServer(serverId).collect { s ->
                    if (s == null) { finish(); return@collect }
                    val wasRunning = running
                    server = s
                    if (workDir == null) workDir = BackupRunner.workDir(this@PlayersActivity, s)
                    supportActionBar?.subtitle = s.name
                    if (running && !wasRunning) refreshAll() else render()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.players_refresh).setIcon(R.drawable.ic_refresh)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { refreshAll(); return true }
        return super.onOptionsItemSelected(item)
    }

    /** Re-reads the list files and, when running, asks the server who is online. */
    private fun refreshAll() {
        lifecycleScope.launch {
            val s = server ?: repository.getServer(serverId).first() ?: return@launch
            server = s
            val dir = workDir ?: BackupRunner.workDir(this@PlayersActivity, s).also { workDir = it }
            roster = withContext(Dispatchers.IO) { PlayerManager.readRoster(dir) }
            render()
            if (running) {
                onlineAsked = true
                online = PlayerManager.queryOnline(serverId, dir)
            } else {
                onlineAsked = false
                online = null
            }
            render()
        }
    }

    private fun render() {
        val isRunning = running
        binding.tvStoppedNote.visibility = if (isRunning) View.GONE else View.VISIBLE
        binding.btnNameActions.isEnabled = isRunning
        binding.btnNameActions.alpha = if (isRunning) 1f else 0.38f

        switchProgrammatic = true
        binding.swWhitelist.isChecked = roster.whitelistOn
        switchProgrammatic = false

        val box = binding.sections
        box.removeAllViews()

        val onlineNames = online?.names ?: emptyList()
        val onlineTitle = when {
            !isRunning -> getString(R.string.pl_online_title_stopped)
            online != null -> getString(R.string.players_online_title, online!!.online, online!!.max)
            onlineAsked -> getString(R.string.pl_online_title_waiting)
            else -> getString(R.string.pl_online_title_stopped)
        }
        val onlineEmpty = when {
            !isRunning -> getString(R.string.pl_online_needs_running)
            online == null && onlineAsked -> getString(R.string.players_asking)
            else -> getString(R.string.players_nobody)
        }
        addSection(box, onlineTitle, onlineNames, onlineEmpty)
        addSection(box, getString(R.string.pl_ops_title, roster.ops.size), roster.ops, getString(R.string.pl_ops_empty))
        addSection(box, getString(R.string.pl_banned_title, roster.banned.size), roster.banned, getString(R.string.pl_banned_empty))
        addSection(box, getString(R.string.pl_whitelist_title, roster.whitelist.size), roster.whitelist, getString(R.string.pl_whitelist_empty))
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun addSection(parent: LinearLayout, title: String, names: List<String>, emptyText: String) {
        val header = TextView(this).apply {
            text = title
            setTextColor(ContextCompat.getColor(context, R.color.on_surface_variant))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = true
            letterSpacing = 0.05f
            setPadding(dp(4), dp(20), dp(4), dp(8))
        }
        parent.addView(header)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_section_card)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        if (names.isEmpty()) {
            card.addView(TextView(this).apply {
                text = emptyText
                setTextColor(ContextCompat.getColor(context, R.color.on_surface_variant))
                textSize = 13f
                setPadding(dp(12), dp(12), dp(12), dp(12))
            })
        } else {
            names.forEachIndexed { i, name ->
                if (i > 0) card.addView(View(this).apply {
                    setBackgroundColor(ContextCompat.getColor(context, R.color.outline_variant))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                        marginStart = dp(12); marginEnd = dp(12)
                    }
                })
                card.addView(playerRow(name))
            }
        }
        parent.addView(card)
    }

    private fun isIn(list: List<String>, name: String) = list.any { it.equals(name, ignoreCase = true) }

    private fun playerRow(name: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(12), 0, dp(4), 0)
        }
        row.addView(TextView(this).apply {
            text = name
            setTextColor(ContextCompat.getColor(context, R.color.on_surface))
            textSize = 15f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        // Status chips: where else this player appears.
        if (isIn(online?.names ?: emptyList(), name)) row.addView(chip(getString(R.string.pl_chip_online), R.color.tertiary))
        if (isIn(roster.ops, name)) row.addView(chip(getString(R.string.pl_chip_op), R.color.primary))
        if (isIn(roster.banned, name)) row.addView(chip(getString(R.string.pl_chip_banned), R.color.error))
        if (isIn(roster.whitelist, name)) row.addView(chip(getString(R.string.pl_chip_whitelist), R.color.secondary))

        if (running) {
            row.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_more_vert)
                setColorFilter(ContextCompat.getColor(context, R.color.on_surface_variant))
                background = null
                contentDescription = getString(R.string.pl_actions_for, name)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener { v -> showActions(v, name) }
            })
            row.setOnClickListener { showActions(it, name) }
        }
        return row
    }

    private fun chip(text: String, colorRes: Int): View = TextView(this).apply {
        this.text = text
        textSize = 10f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(context, colorRes))
        setBackgroundResource(R.drawable.bg_port_chip)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
    }

    /** Only the actions that change something for this player. */
    private fun actionsFor(name: String): List<Action> {
        val list = mutableListOf<Action>()
        list += if (isIn(roster.ops, name)) Action.DEOP else Action.OP
        if (isIn(online?.names ?: emptyList(), name)) list += Action.KICK
        list += if (isIn(roster.banned, name)) Action.PARDON else Action.BAN
        list += if (isIn(roster.whitelist, name)) Action.WL_REMOVE else Action.WL_ADD
        return list
    }

    private fun showActions(anchor: View, name: String) {
        val popup = PopupMenu(this, anchor)
        val actions = actionsFor(name)
        actions.forEachIndexed { i, a -> popup.menu.add(0, i, i, a.labelRes) }
        popup.setOnMenuItemClickListener { item ->
            val a = actions[item.itemId]
            if (a.confirm) confirm(a, name) else perform(a, name)
            true
        }
        popup.show()
    }

    private fun actOnTypedName() {
        val name = binding.etName.text?.toString()?.trim().orEmpty()
        if (!PlayerManager.isValidName(name)) {
            binding.etName.error = getString(R.string.players_invalid_name)
            return
        }
        if (!running) {
            Toast.makeText(this, R.string.players_start_first, Toast.LENGTH_SHORT).show()
            return
        }
        showActions(binding.btnNameActions, name)
    }

    private fun confirm(a: Action, name: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pl_ban_confirm_title, name))
            .setMessage(R.string.pl_ban_confirm_msg)
            .setPositiveButton(R.string.player_ban) { _, _ -> perform(a, name) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun perform(a: Action, name: String) {
        val ok = PlayerManager.command(serverId, a.command, name)
        Toast.makeText(
            this,
            if (ok) getString(R.string.pl_done, getString(a.labelRes), name)
            else getString(R.string.players_send_failed),
            Toast.LENGTH_SHORT
        ).show()
        if (ok) {
            binding.etName.text?.clear()
            // The server writes ops/banned/whitelist json right after the command.
            lifecycleScope.launch { delay(800); refreshAll() }
        }
    }

    private fun setWhitelist(on: Boolean) {
        val dir = workDir ?: return
        lifecycleScope.launch {
            val ok = if (running) PlayerManager.setWhitelist(serverId, on)
            else withContext(Dispatchers.IO) { PlayerManager.setWhitelistInProperties(dir, on) }
            Toast.makeText(
                this@PlayersActivity,
                if (!ok) getString(R.string.players_send_failed)
                else getString(if (on) R.string.pl_whitelist_on else R.string.pl_whitelist_off),
                Toast.LENGTH_SHORT
            ).show()
            delay(if (running) 800 else 0)
            refreshAll()
        }
    }
}

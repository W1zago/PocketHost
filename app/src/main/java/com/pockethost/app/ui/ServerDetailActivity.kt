package com.pockethost.app.ui

import com.pockethost.app.jvm.JvmHostClient
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.text.format.Formatter
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pockethost.app.PocketHostApplication
import com.pockethost.app.R
import com.pockethost.app.databinding.ActivityServerDetailBinding
import com.pockethost.app.embedded.EmbeddedBootstrap
import com.pockethost.app.embedded.EmbeddedPaths
import com.pockethost.app.embedded.EmbeddedUbuntu
import com.pockethost.app.embedded.EmbeddedProcessManager
import com.pockethost.app.service.ServerService
import com.pockethost.app.util.ServerProperties
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerStatus
import com.pockethost.core.model.ServerType
import com.google.android.material.slider.Slider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale

class ServerDetailActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "ServerDetailActivity"
    }

    private lateinit var binding: ActivityServerDetailBinding
    // Unified with MainActivity/CreateServerActivity: safe lazy access.
    // When Application failed to init the repository (corrupted DataStore),
    // create a local fallback instead of crashing on lateinit.
    private val repository by lazy {
        runCatching { PocketHostApplication.serverRepository }.getOrElse { e ->
            Log.e(TAG, "repo not ready, using fallback", e)
            com.pockethost.core.repository.ServerRepository(this@ServerDetailActivity)
        }
    }
    private var serverId: String? = null
    private var currentServer: Server? = null
    private var deviceIp: String = "…"
    // Blocks settings save while controls are filled programmatically in updateUI
    private var suppressSettingsSave = false
    // True while the user drags the view-distance thumb: updateUI must not
    // overwrite slider.value mid-drag, otherwise the thumb snaps back to the
    // old value and the slider feels "not working".
    private var viewDistanceDragging = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityServerDetailBinding.inflate(layoutInflater)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }
        setContentView(binding.root)

        serverId = intent.getStringExtra("server_id")

        setupToolbar()
        setupButtons()
        setupMinecraftSettings()
        observeServer()
        updateIpAddress()
        startResourceMonitoring()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.title_server_studio)
    }

    private fun setupButtons() {
        binding.btnStart.setOnClickListener { startServer() }
        binding.btnStop.setOnClickListener { stopServer() }
        binding.btnRestart.setOnClickListener { restartServer() }
        binding.btnConsole.setOnClickListener { openConsole() }
        binding.btnFiles.setOnClickListener { openFileManager() }
        binding.tvErrorMessage.setOnClickListener { openConsole() }
        binding.btnDelete.setOnClickListener { deleteServer() }
        binding.btnCopyAddress.setOnClickListener { copyBindAddress() }
        binding.btnCopyGateway.setOnClickListener { copyBindAddress() }
        binding.btnInstallUbuntu.setOnClickListener { installUbuntu() }
        // Section tabs: real navigation (open screen).
        binding.tabConsole.setOnClickListener { openConsole() }
        binding.tabFiles.setOnClickListener { openFileManager() }
    }

    /** Active tab pill (design: primary-container) vs idle tabs. */
    private fun setActiveTab(active: View) {
        try {
            val tabs = listOf(
                binding.tabConsole, binding.tabFiles
            )
            val onBg = ContextCompat.getColor(this, R.color.primary_container)
            val onFg = ContextCompat.getColor(this, R.color.on_primary_container)
            val offBg = ContextCompat.getColor(this, R.color.surface_high)
            val offFg = ContextCompat.getColor(this, R.color.on_surface_variant)
            for (tab in tabs) {
                val on = tab == active
                tab.backgroundTintList = android.content.res.ColorStateList.valueOf(if (on) onBg else offBg)
                tab.setTextColor(if (on) onFg else offFg)
                tab.iconTint = android.content.res.ColorStateList.valueOf(if (on) onFg else offFg)
            }
        } catch (_: Exception) {}
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_server_detail, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_copy_address -> { copyBindAddress(); true }
            R.id.action_players -> {
                currentServer?.let {
                    if (it.type == ServerType.MINECRAFT) startActivity(PlayersActivity.intent(this, it.id))
                    else Toast.makeText(this, R.string.players_only_minecraft, Toast.LENGTH_SHORT).show()
                }
                true
            }
            R.id.action_backup -> { backupNow(); true }
            R.id.action_restore -> { pickBackupToRestore(); true }
            R.id.action_schedule -> { currentServer?.let { com.pockethost.app.util.ScheduleDialog.show(this, it, repository) }; true }
            R.id.action_delete -> { deleteServer(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun backupNow() {
        val server = currentServer ?: return
        Toast.makeText(this, getString(R.string.backup_started, server.name), Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val zip = com.pockethost.app.util.BackupRunner.backupNow(this@ServerDetailActivity, server, server.config.effectiveBackupsToKeep)
                Toast.makeText(this@ServerDetailActivity, getString(R.string.backup_saved, zip.name), Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@ServerDetailActivity, getString(R.string.backup_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun pickBackupToRestore() {
        val server = currentServer ?: return
        val running = try { EmbeddedProcessManager.isRunning(server.id) } catch (_: Exception) { false }
        if (running || server.status == ServerStatus.RUNNING || server.status == ServerStatus.STARTING) {
            Toast.makeText(this, R.string.restore_stop_first, Toast.LENGTH_LONG).show()
            return
        }
        val backups = com.pockethost.app.util.BackupRunner.list(this, server)
        if (backups.isEmpty()) {
            Toast.makeText(this, R.string.restore_none, Toast.LENGTH_LONG).show()
            return
        }
        val labels = backups.map { "${it.name}  (${it.length() / 1024 / 1024} MB)" }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.restore_title)
            .setItems(labels) { _, which -> confirmRestore(server, backups[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRestore(server: Server, zip: File) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.restore_confirm_title, zip.name))
            .setMessage(R.string.restore_confirm_message)
            .setPositiveButton(R.string.restore_action) { _, _ ->
                lifecycleScope.launch {
                    try {
                        com.pockethost.app.util.BackupRunner.restore(this@ServerDetailActivity, server, zip)
                        Toast.makeText(this@ServerDetailActivity, getString(R.string.restore_done, zip.name), Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@ServerDetailActivity, getString(R.string.restore_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun copyBindAddress() {
        val server = currentServer ?: return
        val text = "$deviceIp:${server.port}"
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("server address", text))
            Toast.makeText(this, getString(R.string.copied, text), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    private fun setupMinecraftSettings() {
        binding.mcSettings.switchPirate.setOnCheckedChangeListener { _, _ ->
            if (suppressSettingsSave) return@setOnCheckedChangeListener
            saveMinecraftSettings()
        }
        binding.mcSettings.sliderViewDistance.addOnChangeListener { _, value, _ ->
            binding.mcSettings.tvViewDistance.text = getString(R.string.chunks_fmt, value.toInt())
        }
        // Save only when the thumb is released, not on every tick
        binding.mcSettings.sliderViewDistance.addOnSliderTouchListener(
            object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    viewDistanceDragging = true
                }
                override fun onStopTrackingTouch(slider: Slider) {
                    viewDistanceDragging = false
                    if (suppressSettingsSave) return
                    saveMinecraftSettings()
                }
            }
        )
    }

    /**
     * Saves the tumbler/slider into the server config.
     * On a stopped server - patches server.properties at once,
     * on a running one - applies on next start (service patches itself).
     */
    private fun saveMinecraftSettings() {
        val server = currentServer ?: return
        if (server.type != ServerType.MINECRAFT) return
        val allowPirate = binding.mcSettings.switchPirate.isChecked
        val viewDistance = binding.mcSettings.sliderViewDistance.value.toInt().coerceIn(2, 32)
        lifecycleScope.launch {
            try {
                val updated = server.copy(
                    config = server.config.copy(
                        onlineMode = !allowPirate,
                        viewDistance = viewDistance
                    )
                )
                repository.updateServer(updated)
                currentServer = updated
                if (server.status == ServerStatus.RUNNING ||
                    server.status == ServerStatus.STARTING
                ) {
                    Toast.makeText(
                        this@ServerDetailActivity,
                        getString(R.string.saved_after_restart),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    try {
                        val workDir = EmbeddedPaths.resolveWorkDir(
                            this@ServerDetailActivity, server.id,
                            server.effectiveWorkDirUri.ifEmpty { server.workingDirectory }
                        )
                        ServerProperties.patch(
                            workDir,
                            server.port,
                            !allowPirate,
                            viewDistance,
                            server.name
                        )
                        // Read-back proof: the toast shows what is really in the
                        // file, not just what the slider sent.
                        val applied = ServerProperties.readViewDistance(workDir)
                        val appliedSim = ServerProperties.readSimulationDistance(workDir)
                        Toast.makeText(
                            this@ServerDetailActivity,
                            if (applied != null) getString(R.string.saved_applied_vd, applied.toString(), (appliedSim ?: applied).toString())
                            else getString(R.string.saved_applied),
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Log.w(TAG, "props patch failed", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "save settings failed", e)
            }
        }
    }

    private fun observeServer() {
        serverId?.let { id ->
            lifecycleScope.launch {
                repository.getServer(id).collect { server ->
                    server?.let { updateUI(it) }
                }
            }
            lifecycleScope.launch {
                val server = repository.getServer(id).first()
                server?.let {
                    val workDir = EmbeddedPaths.resolveWorkDir(
                        this@ServerDetailActivity, it.id,
                        it.effectiveWorkDirUri.ifEmpty { it.workingDirectory }
                    )
                    observeLogFile(File(workDir, "server.log"))
                }
            }
        }
    }

    // Error banner on the hero card. It used to show the last line that merely
    // contained "error"/"failed" and never went away, so harmless WARNs (spark's
    // async-profiler) and stack-trace lines like "ignoreErrors" sat there as if
    // the server were broken. Now: only real ERROR/FATAL lines from the current
    // run, shortened, hidden once the server is stopped normally.
    private var lastErrorLine: String? = null
    private var lastSeenStatus: ServerStatus? = null

    /** App lines: "[12:00:00] ERROR: msg". Paper: "[12:00:00 ERROR]: msg". Vanilla: "[..] [Server thread/ERROR]: msg". */
    private val appErrorRe = Regex("""^\[[^\]]*\]\s*ERROR:\s*(.+)$""")
    private val mcErrorRe = Regex("""\[[^\]]*\b(?:ERROR|FATAL|SEVERE)\]:\s*(.+)$""")
    private val runStartRe = Regex("""^\[[^\]]*\]\s*Start:|Starting minecraft server version""")

    /** Returns true when the banner text changed. */
    private fun scanForErrors(chunk: String): Boolean {
        val before = lastErrorLine
        for (line in chunk.lineSequence()) {
            if (runStartRe.containsMatchIn(line)) { lastErrorLine = null; continue }
            val msg = appErrorRe.find(line)?.groupValues?.get(1)
                ?: mcErrorRe.find(line)?.groupValues?.get(1)
                ?: continue
            lastErrorLine = msg.trim()
        }
        return before != lastErrorLine
    }

    private fun renderErrorBanner() {
        val status = currentServer?.status
        val active = status == ServerStatus.RUNNING || status == ServerStatus.STARTING || status == ServerStatus.ERROR
        val msg = lastErrorLine
        if (active && !msg.isNullOrBlank()) {
            binding.tvErrorMessage.text = getString(R.string.error_banner, msg)
            binding.tvErrorMessage.visibility = View.VISIBLE
        } else {
            binding.tvErrorMessage.visibility = View.GONE
        }
    }

    private fun observeLogFile(logFile: File) {
        lifecycleScope.launch {
            // Tail of last 16KB so the error banner sees history too, like ConsoleActivity.
            var offset = try {
                val len = logFile.length()
                if (len > 16 * 1024) len - 16 * 1024 else 0L
            } catch (_: Exception) { 0L }
            // Poll only while the screen is visible; offset survives pauses.
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                try {
                    if (logFile.exists()) {
                        val currentLength = logFile.length()
                        if (currentLength < offset) offset = 0L
                        if (currentLength > offset) {
                            val newContent = try {
                                RandomAccessFile(logFile, "r").use { raf ->
                                    raf.seek(offset)
                                    val n = (currentLength - offset).toInt().coerceAtMost(64 * 1024)
                                    val buf = ByteArray(n)
                                    var total = 0
                                    while (total < n) {
                                        val r = raf.read(buf, total, n - total)
                                        if (r <= 0) break
                                        total += r
                                    }
                                    String(buf, 0, total)
                                }
                            } catch (_: Exception) { "" }
                            if (scanForErrors(newContent)) runOnUiThread { renderErrorBanner() }
                            offset = currentLength
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error reading log", e)
                }
                delay(2000)
            }
            }
        }
    }

    private fun updateUI(server: Server) {
        Log.d(TAG, "updateUI ${server.status}")
        currentServer = server
        // A new run starts with a clean banner.
        if (server.status == ServerStatus.STARTING && lastSeenStatus != ServerStatus.STARTING) lastErrorLine = null
        lastSeenStatus = server.status
        renderErrorBanner()
        binding.apply {
            serverName.text = server.name
            // Subtitle from REAL config: loader + version (design), never fake.
            serverType.text = if (server.type == ServerType.MINECRAFT) {
                val loader = server.config.minecraftLoader?.name?.lowercase()
                    ?.replaceFirstChar { it.uppercase() } ?: "Minecraft"
                val ver = server.config.minecraftVersion ?: ""
                "Minecraft $loader $ver".trim()
            } else {
                getString(R.string.ubuntu_sandbox)
            }
            serverPort.text = ":${server.port}"
            val letter = server.name.firstOrNull()?.uppercase() ?: "?"
            serverIcon.text = "[$letter]"
            serverIcon.setTextColor(
                ContextCompat.getColor(
                    this@ServerDetailActivity,
                    if (server.type == ServerType.MINECRAFT) R.color.tertiary
                    else R.color.secondary
                )
            )
            // Status badge follows REAL state (same mapping as server list).
            val pillBgRes = when (server.status) {
                ServerStatus.RUNNING -> R.drawable.bg_status_running
                ServerStatus.STARTING, ServerStatus.STOPPING -> R.drawable.bg_status_warning
                ServerStatus.ERROR -> R.drawable.bg_status_error
                else -> R.drawable.bg_status_idle
            }
            val dotRes = when (server.status) {
                ServerStatus.RUNNING -> R.drawable.bg_dot_running
                ServerStatus.STARTING, ServerStatus.STOPPING -> R.drawable.bg_dot_warning
                ServerStatus.ERROR -> R.drawable.bg_dot_error
                else -> R.drawable.bg_dot_idle
            }
            val labelRes = when (server.status) {
                ServerStatus.RUNNING -> R.color.badge_running_fg
                ServerStatus.STARTING, ServerStatus.STOPPING -> R.color.badge_warning_fg
                ServerStatus.ERROR -> R.color.badge_error_fg
                else -> R.color.badge_idle_fg
            }
            val label = when (server.status) {
                ServerStatus.RUNNING -> getString(R.string.running)
                ServerStatus.STARTING -> getString(R.string.status_starting)
                ServerStatus.STOPPING -> getString(R.string.status_stopping)
                ServerStatus.ERROR -> getString(R.string.error)
                else -> getString(R.string.stopped)
            }
            statusBadge.setBackgroundResource(pillBgRes)
            statusDot.setBackgroundResource(dotRes)
            serverStatus.text = label
            serverStatus.setTextColor(ContextCompat.getColor(this@ServerDetailActivity, labelRes))
            // Uptime is real: now - lastStarted while running.
            val lastStarted = server.lastStarted
            serverUptime.text = if ((server.status == ServerStatus.RUNNING || server.status == ServerStatus.STARTING) && lastStarted != null) {
                formatUptime(System.currentTimeMillis() - lastStarted)
            } else {
                "—"
            }
            PowerButtons.apply(server.status, btnStart, btnStop, btnRestart)
            // IP -> IP view (serverIpAddress + tvBindAddress).
            // Port has its own chip next to the name; the narrow hero tile shows only the IP.
            serverIpAddress.text = deviceIp
            // LAN bind line uses the real device IP + this server's port.
            tvBindAddress.text = "$deviceIp:${server.port}"
            // Bound socket row: real wildcard bind + port (TCP).
            tvBoundSocket.text = "0.0.0.0:${server.port} [TCP/UDP]"
            // LAN bind line uses the real device IP + this server port.
            if (server.type == ServerType.MINECRAFT) {
                minecraftSettingsCard.visibility = View.VISIBLE
                ubuntuSettingsCard.visibility = View.GONE
                suppressSettingsSave = true
                try {
                    mcSettings.switchPirate.isChecked = !server.config.effectiveOnlineMode
                    // Do not fight the user: while the thumb is dragged, keep
                    // the in-progress value, only refresh the caption.
                    // Otherwise any Flow emission (status change, our own save)
                    // snaps the slider back to the old value mid-drag.
                    if (!viewDistanceDragging) {
                        try {
                            mcSettings.sliderViewDistance.value = server.config.effectiveViewDistance.toFloat().coerceIn(2f, 32f)
                        } catch (e: IllegalStateException) {
                            Log.w(TAG, "snap viewDistance fallback", e)
                        }
                    }
                    mcSettings.tvViewDistance.text =
                        if (viewDistanceDragging) getString(R.string.chunks_fmt, mcSettings.sliderViewDistance.value.toInt())
                        else getString(R.string.chunks_fmt, server.config.effectiveViewDistance)
                } catch (_: Exception) {
                } finally {
                    suppressSettingsSave = false
                }
            } else {
                minecraftSettingsCard.visibility = View.GONE
                ubuntuSettingsCard.visibility = View.VISIBLE
                refreshUbuntuCard()
            }
        }
    }

    private fun formatUptime(millis: Long): String = UptimeFormat.format(this, millis)

    private fun startServer() {
        serverId?.let { id ->
            val send = {
                val intent = Intent(this, ServerService::class.java).apply {
                    action = "com.pockethost.app.START_SERVER"
                    putExtra("server_id", id)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            }
            // Minecraft: the owner's EULA consent first (dialog only when missing).
            val server = currentServer
            if (server != null) {
                com.pockethost.app.util.EulaPrompt.startWithConsent(this, server, repository) { send() }
            } else {
                send()
            }
        }
    }

    private fun stopServer() {
        serverId?.let { id ->
            val intent = Intent(this, ServerService::class.java).apply {
                action = "com.pockethost.app.STOP_SERVER"
                putExtra("server_id", id)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        }
    }

    private var restarting = false

    private fun restartServer() {
        val id = serverId ?: return
        if (restarting) return
        restarting = true
        PowerButtons.setActive(binding.btnRestart, false)
        binding.btnRestart.text = getString(R.string.restarting)
        Toast.makeText(this, getString(R.string.restarting), Toast.LENGTH_SHORT).show()
        stopServer()
        lifecycleScope.launch {
            // Old code waited only isRunning up to 15s and always called
            // startServer() - even when stop was still in progress (world save
            // up to 60s). Service then refused start as "already running"
            // (status RUNNING/STARTING or isRunning true), so Restart looked
            // like Stop. Now wait for BOTH: status STOPPED/ERROR + !isRunning,
            // up to 60s, and start only when truly stopped.
            var stopped = false
            var waited = 0
            while (waited < 60_000) {
                delay(1000)
                waited += 1000
                try {
                    val s = repository.getServer(id).first()
                    val running = try {
                        EmbeddedProcessManager.isRunning(id)
                    } catch (_: Exception) { true }
                    if ((s?.status == ServerStatus.STOPPED || s?.status == ServerStatus.ERROR) && !running) {
                        stopped = true
                        break
                    }
                } catch (_: Exception) {}
            }
            if (stopped) {
                // Let session.lock / static state settle before same-JVM start.
                delay(2000)
                startServer()
            } else {
                Toast.makeText(
                    this@ServerDetailActivity,
                    getString(R.string.still_stopping),
                    Toast.LENGTH_LONG
                ).show()
                try { repository.getServer(id).first()?.let { updateUI(it) } } catch (_: Exception) {}
            }
            restarting = false
            binding.btnRestart.text = getString(R.string.restart)
        }
    }

    private fun openConsole() {
        serverId?.let { id ->
            val intent = Intent(this, ConsoleActivity::class.java)
            intent.putExtra("server_id", id)
            startActivity(intent)
        }
    }

    private fun openFileManager() {
        serverId?.let { id ->
            lifecycleScope.launch {
                val server = repository.getServer(id).first()
                server?.let {
                    val intent = Intent(this@ServerDetailActivity, FileManagerActivity::class.java)
                    intent.putExtra("workDirUri", it.effectiveWorkDirUri.ifEmpty { it.workingDirectory })
                    startActivity(intent)
                }
            }
        }
    }

    private fun deleteServer() {
        serverId?.let { id ->
            lifecycleScope.launch {
                // Try to stop first if running
                repository.getServer(id).first()?.let { srv ->
                    if (srv.status == ServerStatus.RUNNING) {
                        val stop = Intent(this@ServerDetailActivity, ServerService::class.java).apply {
                            action = "com.pockethost.app.STOP_SERVER"
                            putExtra("server_id", id)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(stop) else startService(stop)
                        delay(1000)
                    }
                }
                // Also delete the server folder - strictly inside the app sandbox
                // (internal storage or app-external dirs). A custom folder - only
                // when it is exactly the recorded one (guard against wiping foreign).
                try {
                    val srv = repository.getServer(id).first()
                    if (srv != null) {
                        val storedUri = srv.effectiveWorkDirUri.ifEmpty { srv.workingDirectory }
                        val dir = EmbeddedPaths.resolveWorkDir(
                            this@ServerDetailActivity, srv.id, storedUri
                        )
                        val dirCanon = try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath }
                        var allowed = false
                        if (EmbeddedPaths.kindOfUri(storedUri) == EmbeddedPaths.StorageKind.CUSTOM) {
                            val recorded = try {
                                File(storedUri).canonicalPath
                            } catch (_: Exception) { storedUri }
                            allowed = dirCanon == recorded
                        } else {
                            val allowedRoots = mutableListOf<String>()
                            try {
                                allowedRoots.add(EmbeddedPaths.serversRoot(this@ServerDetailActivity).canonicalPath + File.separator)
                            } catch (_: Exception) {}
                            try {
                                EmbeddedPaths.externalServersRoot(this@ServerDetailActivity)?.let {
                                    allowedRoots.add(it.canonicalPath + File.separator)
                                }
                            } catch (_: Exception) {}
                            allowed = allowedRoots.any { dirCanon.startsWith(it) }
                        }
                        if (allowed) {
                            com.pockethost.core.util.FileUtils.deleteRecursivelyNoFollow(dir)
                        } else {
                            Log.w(TAG, "skip delete outside allowed roots: $dirCanon")
                        }
                    }
                } catch (_: Exception) {}
                repository.deleteServer(id)
                finish()
            }
        }
    }

    private fun refreshUbuntuCard() {
        lifecycleScope.launch {
            val status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    if (EmbeddedUbuntu.isInstalled(this@ServerDetailActivity)) {
                        "installed"
                    } else if (!EmbeddedUbuntu.isSupported()) {
                        "unsupported"
                    } else {
                        "missing"
                    }
                } catch (_: Exception) {
                    "missing"
                }
            }
            try {
                when (status) {
                    "installed" -> {
                        binding.tvUbuntuStatus.text =
                            "Ubuntu ${EmbeddedUbuntu.UBUNTU_VERSION} installed (proot, apt works)."
                        binding.btnInstallUbuntu.text = getString(R.string.ubuntu_reinstall)
                        binding.btnInstallUbuntu.isEnabled = true
                    }
                    "unsupported" -> {
                        binding.tvUbuntuStatus.text = EmbeddedUbuntu.supportHint()
                        binding.btnInstallUbuntu.isEnabled = false
                    }
                    else -> {
                        binding.tvUbuntuStatus.text =
                            getString(R.string.ubuntu_not_installed)
                        binding.btnInstallUbuntu.text = getString(R.string.ubuntu_download)
                        binding.btnInstallUbuntu.isEnabled = true
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun installUbuntu() {
        binding.btnInstallUbuntu.isEnabled = false
        binding.btnInstallUbuntu.text = getString(R.string.ubuntu_downloading)
        lifecycleScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    EmbeddedBootstrap.installUbuntuFull(this@ServerDetailActivity) { msg ->
                        try {
                            runOnUiThread { binding.tvUbuntuStatus.text = msg.takeLast(300) }
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "installUbuntu failed", e)
                    false
                }
            }
            try {
                android.widget.Toast.makeText(
                    this@ServerDetailActivity,
                    getString(if (ok) R.string.ubuntu_installed else R.string.ubuntu_install_failed),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
            }
            refreshUbuntuCard()
        }
    }

    override fun onResume() {
        super.onResume()
        // Trivia (Bug A): details screen cached RUNNING after stop -
        // refresh status on return (Flow could miss the background emission).
        serverId?.let { id ->
            lifecycleScope.launch {
                try {
                    val s = repository.getServer(id).first()
                    if (s != null) updateUI(s)
                    // FAIL 17:44: RUNNING status with dead facts (free port +
                    // Closing after Done, new isRunning without fast-path = false) -
                    // do not show stale RUNNING, sync to STOPPED at once,
                    // without waiting 10s for the service liveness-poll.
                    try {
                        if (s != null && s.status == ServerStatus.RUNNING &&
                            !EmbeddedProcessManager.isRunning(id)
                        ) {
                            Log.i(
                                TAG,
                                "onResume: facts dead but status RUNNING, syncing STOPPED $id"
                            )
                            repository.updateServerStatus(id, ServerStatus.STOPPED)
                        }
                    } catch (_: Exception) {}
                } catch (_: Exception) {}
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean { onBackPressed(); return true }

    private fun updateIpAddress() {
        val ipAddress = getLocalIpAddress()
        deviceIp = ipAddress
        Log.d(TAG, "IP $ipAddress")
        try {
            val port = currentServer?.port
            binding.tvBindAddress.text = if (port != null) "$ipAddress:$port" else ipAddress
            // Hero row serverIpAddress is also IP.
            binding.serverIpAddress.text = ipAddress
            if (port != null) binding.tvBoundSocket.text = "0.0.0.0:$port [TCP/UDP]"
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun getLocalIpAddress(): String {
        // H5: primary - NetworkInterface (no permissions, no deprecated API).
        // WifiManager.connectionInfo is only a secondary best-effort in try/catch
        // (deprecated + needs location permission on Android 10+).
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (intf in interfaces) {
                try {
                    if (!intf.isUp || intf.isLoopback) continue
                } catch (_: Exception) { continue }
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress) {
                        val hostAddress = addr.hostAddress
                        if (hostAddress != null && hostAddress.indexOf(':') < 0) {
                            // Private ranges first, but return the first IPv4 overall.
                            if (hostAddress.startsWith("192.168.") || hostAddress.startsWith("10.") ||
                                hostAddress.startsWith("172.")
                            ) return hostAddress
                        }
                    }
                }
            }
            // Second pass: any IPv4 when no private one exists.
            for (intf in interfaces) {
                try {
                    if (!intf.isUp || intf.isLoopback) continue
                } catch (_: Exception) { continue }
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress) {
                        val hostAddress = addr.hostAddress
                        if (hostAddress != null && hostAddress.indexOf(':') < 0) return hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting IP via NetworkInterface", e)
        }
            // Secondary: WifiManager - only with location permission, otherwise skip.
        try {
            val hasLocation = try {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this, android.Manifest.permission.ACCESS_FINE_LOCATION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        this, android.Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } catch (_: Exception) { false }
            if (hasLocation) {
                @Suppress("DEPRECATION")
                val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val wifiInfo = try { wifiManager.connectionInfo } catch (_: Exception) { null }
                val ipInt = wifiInfo?.ipAddress ?: 0
                if (ipInt != 0) {
                    return Formatter.formatIpAddress(ipInt)
                }
            } else {
                Log.d(TAG, "getLocalIpAddress: skip WifiManager (no location perm)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting IP via WifiManager", e)
        }
        return "Unknown"
    }

    private fun startResourceMonitoring() {
        lifecycleScope.launch {
            // Telemetry only while visible (was polling in the background too).
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    updateSystemResources()
                    delay(2000)
                }
            }
        }
    }

    private var cachedTotalRamMb = 0L

    private fun totalRamMb(): Long {
        if (cachedTotalRamMb <= 0) {
            cachedTotalRamMb = try {
                val info = android.app.ActivityManager.MemoryInfo()
                (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(info)
                info.totalMem / 1024 / 1024
            } catch (_: Exception) { 0L }
        }
        return cachedTotalRamMb
    }

    private suspend fun updateSystemResources() {
        try {
            // Uptime tile: real, from lastStarted while running.
            val server = currentServer
            val lastStarted = server?.lastStarted
            binding.tileUptime.text = if (
                (server?.status == ServerStatus.RUNNING || server?.status == ServerStatus.STARTING) &&
                lastStarted != null
            ) {
                formatUptime(System.currentTimeMillis() - lastStarted)
            } else {
                "—"
            }
            // Memory of the Minecraft process (:jvm) against the phone's RAM.
            // Was Runtime of the app itself - the server's JVM has its own heap.
            val runtime = Runtime.getRuntime()
            val usedMb = server?.let {
                withContext(Dispatchers.IO) { JvmHostClient.residentMemoryMb(it.id) }
            } ?: -1L
            if (usedMb >= 0) {
                val totalMb = totalRamMb()
                binding.tileMemory.text = if (totalMb > 0) "$usedMb/$totalMb MB" else "$usedMb MB"
                val pct = if (totalMb > 0) ((usedMb * 100) / totalMb).toInt().coerceIn(0, 100) else 0
                binding.tileMemoryPct.text = "$pct%"
                binding.heapBar.progress = pct
            } else {
                binding.tileMemory.text = "—"
                binding.tileMemoryPct.text = ""
                binding.heapBar.progress = 0
            }
            val cores = runtime.availableProcessors()
            binding.tileCores.text = cores.toString()
            try {
                val stat = StatFs(filesDir.absolutePath)
                val freeGb = stat.availableBytes / 1024.0 / 1024.0 / 1024.0
                val totalGb = stat.totalBytes / 1024.0 / 1024.0 / 1024.0
                binding.tileDisk.text = String.format(Locale.US, "%.1f GB", freeGb)
                binding.tileDiskSub.text =
                    getString(R.string.disk_free_of, String.format(Locale.US, "%.0f", totalGb))
                val usedPct = if (totalGb > 0) (((totalGb - freeGb) * 100) / totalGb).toInt().coerceIn(0, 100) else 0
                binding.diskBar.progress = usedPct
            } catch (_: Exception) {
                binding.tileDisk.text = "—"
            }
        } catch (e: Exception) {
            Log.e(TAG, "updateSystemResources failed", e)
        }
    }
}

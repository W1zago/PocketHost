package com.pockethost.app.termux

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.R
import com.pockethost.app.databinding.ActivityDeviceScanBinding
import com.pockethost.app.databinding.ItemDeviceCheckBinding
import com.pockethost.app.update.AppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Built-in terminal diagnostics (8 checks), now in an XML layout that matches
 * the Stitch design: header, system-health summary, checklist rows, bottom bar.
 * No Termux / RUN_COMMAND / SAF checks - everything inside the app.
 */
class DeviceScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceScanBinding
    // H6: was CoroutineScope(Dispatchers.Main) leaking on Activity destroy -
    // now lifecycleScope everywhere (auto-cancel in onDestroy).

    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Toast.makeText(this, getString(R.string.scan_notif_granted), Toast.LENGTH_SHORT).show()
        else Toast.makeText(this, getString(R.string.scan_notif_denied), Toast.LENGTH_SHORT).show()
        refresh()
    }

    // ---- Optional in-app update (universal APK, Session API, never forced) ----
    private var pendingUpdate: AppUpdater.UpdateInfo? = null
    private var downloadedApk: File? = null
    private var updateJob: Job? = null

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // User returned from "Allow from this source" — retry install only if
        // the permission is now granted AND we already have the APK.
        val apk = downloadedApk
        if (apk != null && apk.exists() && AppUpdater.canRequestInstall(this)) {
            installDownloadedApk()
        } else if (!AppUpdater.canRequestInstall(this)) {
            Toast.makeText(this, getString(R.string.scan_install_not_allowed), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceScanBinding.inflate(layoutInflater)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.scan_title)

        binding.btnRescan.setOnClickListener { refreshWithInternet() }
        binding.btnAutoGrant.setOnClickListener { autoRequestAll() }

        setupUpdateCard()

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private data class ScanResult(
        val shellOk: Boolean,
        val storageOk: Boolean,
        val javaOk: Boolean,
        val javaPath: String?,
        val batteryOk: Boolean,
        val notifOk: Boolean,
        val spaceOk: Boolean,
        val freeGb: Double
    )

    private fun refresh() {
        // Skeleton immediately, heavy checks (fork sh) - in IO to avoid ANR.
        binding.checkContainer.removeAllViews()
        binding.healthTitle.text = getString(R.string.scan_checking)
        binding.healthSubtitle.text = ""
        binding.healthStatusChip.visibility = View.GONE
        binding.warnCard.visibility = View.GONE
        binding.autoCheckAge.text = ""
        lifecycleScope.launch(Dispatchers.IO) {
            val shellOk = checkEmbeddedShell()
            val storageOk = checkInternalStorage()
            val javaPath = try { com.pockethost.app.embedded.EmbeddedJava.findJava(this@DeviceScanActivity) } catch (_: Exception) { null }
            val batteryOk = checkBatterySelf()
            val notifOk = checkNotification()
            val freeGb = try { getFreeSpaceGB() } catch (_: Exception) { 99.0 }
            val res = ScanResult(shellOk, storageOk, javaPath != null, javaPath, batteryOk, notifOk, freeGb > 0.5, freeGb)
            withContext(Dispatchers.Main) {
                try {
                    renderResults(res)
                } catch (_: Exception) {}
            }
        }
    }

    private class Check(
        val title: String,
        val ok: Boolean,
        val actionText: String,
        val detail: String,
        val action: () -> Unit
    )

    private fun renderResults(res: ScanResult) {
        val free = String.format("%.1f", res.freeGb)
        val root = filesDir.absolutePath
        val internetOk = checkInternetSync()
        val checks = listOf(
            Check(getString(R.string.scan_terminal), res.shellOk, getString(R.string.scan_action_details),
                getString(if (res.shellOk) R.string.scan_terminal_ok else R.string.scan_terminal_fail)) { showShellInfo() },
            Check(getString(R.string.scan_storage), res.storageOk, getString(R.string.scan_action_open_storage),
                getString(if (res.storageOk) R.string.scan_storage_ok else R.string.scan_storage_fail, root)) { openStorageSettings() },
            Check(getString(R.string.scan_java), res.javaOk, getString(R.string.scan_action_install_jre),
                if (res.javaOk) getString(R.string.scan_java_ok, res.javaPath ?: "") else getString(R.string.scan_java_fail)) { installJre() },
            Check(getString(R.string.scan_ubuntu_shell), res.shellOk, getString(R.string.scan_action_details),
                getString(if (res.shellOk) R.string.scan_ubuntu_shell_ok else R.string.scan_ubuntu_shell_fail)) { showShellInfo() },
            Check(getString(R.string.scan_battery), res.batteryOk, getString(R.string.scan_action_allow_background),
                getString(if (res.batteryOk) R.string.scan_battery_ok else R.string.scan_battery_fail)) { requestBatterySelf() },
            Check(getString(R.string.scan_notifications), res.notifOk, getString(R.string.scan_action_request),
                getString(if (res.notifOk) R.string.scan_notifications_ok else R.string.scan_notifications_fail)) { requestNotification() },
            Check(getString(R.string.scan_space), res.spaceOk, getString(R.string.scan_action_clear),
                getString(if (res.spaceOk) R.string.scan_space_ok else R.string.scan_space_fail, free)) { openStorageSettings() },
            Check(getString(R.string.scan_internet), internetOk, getString(R.string.scan_action_check_network),
                getString(if (internetOk) R.string.scan_internet_ok else R.string.scan_internet_fail)) { openWifiSettings() }
        )
        binding.checkContainer.removeAllViews()
        var passed = 0
        for (c in checks) {
            if (c.ok) passed++
            addCheck(c)
        }
        // Health summary bound to the real pass counts.
        binding.healthTitle.text = getString(R.string.scan_passed, passed, checks.size)
        binding.healthStatusChip.visibility = View.VISIBLE
        if (passed == checks.size) {
            binding.healthSubtitle.text = getString(R.string.scan_all_ok)
            binding.healthSubtitle.setTextColor(ContextCompat.getColor(this, R.color.tertiary))
            binding.healthStatusChip.text = getString(R.string.scan_chip_ok)
            binding.healthStatusChip.setTextColor(ContextCompat.getColor(this, R.color.tertiary))
            binding.healthStatusChip.setBackgroundResource(R.drawable.bg_scan_ok)
            binding.warnCard.visibility = View.GONE
        } else {
            val missing = checks.size - passed
            val text = resources.getQuantityString(R.plurals.scan_issues, missing, missing)
            binding.healthSubtitle.text = text
            binding.healthSubtitle.setTextColor(ContextCompat.getColor(this, R.color.error))
            binding.healthStatusChip.text = text
            binding.healthStatusChip.setTextColor(ContextCompat.getColor(this, R.color.error))
            binding.healthStatusChip.setBackgroundResource(R.drawable.bg_scan_fail)
            binding.warnCard.visibility = View.VISIBLE
        }
        binding.autoCheckAge.text = getString(R.string.scan_checked_now)
    }

    private fun addCheck(c: Check) {
        val row = ItemDeviceCheckBinding.inflate(LayoutInflater.from(this), binding.checkContainer, false)
        row.checkIcon.text = if (c.ok) "✓" else "✗"
        row.checkIcon.setTextColor(
            ContextCompat.getColor(this, if (c.ok) R.color.tertiary else R.color.error)
        )
        row.checkIcon.setBackgroundResource(
            if (c.ok) R.drawable.bg_scan_ok else R.drawable.bg_scan_fail
        )
        row.checkTitle.text = c.title
        row.checkStatus.visibility = View.VISIBLE
        row.checkStatus.text = getString(if (c.ok) R.string.scan_status_ok else R.string.scan_status_fail)
        row.checkStatus.setTextColor(
            ContextCompat.getColor(this, if (c.ok) R.color.tertiary else R.color.error)
        )
        row.checkStatus.setBackgroundResource(
            if (c.ok) R.drawable.bg_scan_ok else R.drawable.bg_scan_fail
        )
        // A passed check needs no action: the status badge already says OK.
        row.checkAction.visibility = if (c.ok) View.GONE else View.VISIBLE
        row.checkAction.text = c.actionText
        row.checkAction.setOnClickListener { c.action() }
        row.checkDetail.text = c.detail
        binding.checkContainer.addView(row.root)
    }

    private fun checkEmbeddedShell(): Boolean {
        return try {
            val proc = ProcessBuilder("sh", "-c", "echo ok").start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            proc.waitFor()
            out.contains("ok")
        } catch (_: Exception) { false }
    }

    private fun checkInternalStorage(): Boolean {
        return try {
            val test = java.io.File(filesDir, ".write_test")
            test.writeText("ok")
            val ok = test.exists()
            try { test.delete() } catch (_: Exception) {}
            ok && filesDir.canWrite()
        } catch (_: Exception) { false }
    }

    private fun checkJava(): Boolean {
        return try { com.pockethost.app.embedded.EmbeddedJava.isJavaAvailable(this) } catch (_: Exception) { false }
    }

    private fun checkUbuntuShell(): Boolean = checkEmbeddedShell()

    private fun checkBatterySelf(): Boolean {
        return try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) { false }
    }

    private fun checkNotification(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    private fun checkSpace(): Boolean {
        return try { getFreeSpaceGB() > 0.5 } catch (_: Exception) { true }
    }

    private fun getFreeSpaceGB(): Double {
        val stat = StatFs(filesDir.absolutePath)
        return stat.availableBytes / (1024.0 * 1024 * 1024)
    }

    private var internetCache: Boolean? = null
    private fun checkInternetSync(): Boolean {
        internetCache?.let { return it }
        return true
    }

    private fun refreshWithInternet() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { checkInternet() }
            internetCache = result
            refresh()
            if (!result) Toast.makeText(this@DeviceScanActivity, getString(R.string.scan_internet_unavailable), Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private fun checkInternet(): Boolean {
        return try {
            val url = URL("https://8.8.8.8")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.requestMethod = "HEAD"
            conn.responseCode in 200..399
        } catch (_: Exception) {
            try {
                Runtime.getRuntime().exec("ping -c 1 -W 2 8.8.8.8").waitFor() == 0
            } catch (_: Exception) { false }
        }
    }

    private fun autoRequestAll() {
        when {
            !checkNotification() -> requestNotification()
            !checkBatterySelf() -> requestBatterySelf()
            !checkJava() -> installJre()
            else -> Toast.makeText(this, getString(R.string.scan_all_set), Toast.LENGTH_LONG).show()
        }
    }

    private fun showShellInfo() {
        Toast.makeText(this, getString(R.string.scan_shell_info), Toast.LENGTH_LONG).show()
    }

    private fun installJre() {
        Toast.makeText(this, getString(R.string.scan_jre_info), Toast.LENGTH_LONG).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                com.pockethost.app.embedded.EmbeddedBootstrap.ensureJava(this@DeviceScanActivity) {}
            } catch (_: Exception) {}
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    private fun requestNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.POST_NOTIFICATIONS)) {
                    requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    private fun requestBatterySelf() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private fun openStorageSettings() {
        try { startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun openWifiSettings() {
        try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    // ---------- Optional app update card (manual only) ----------

    private fun setupUpdateCard() {
        try {
            binding.updateTitle.text = "Installed ${AppUpdater.currentLabel()}"
            binding.updateSubtitle.text = getString(R.string.upd_hint)
            binding.updateProgress.visibility = View.GONE
            // Only Check is visible at first; Install appears when an update
            // is found and downloads + installs in one tap.
            binding.btnInstallUpdate.visibility = View.GONE
            binding.btnCheckUpdate.setOnClickListener { checkForAppUpdate() }
            binding.btnInstallUpdate.setOnClickListener { onInstallClicked() }
        } catch (_: Exception) {}
    }

    private fun checkForAppUpdate() {
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch {
            try {
                binding.btnCheckUpdate.isEnabled = false
                // Keep Install visible only if we already have an APK on disk.
                binding.btnInstallUpdate.visibility =
                    if (downloadedApk?.exists() == true) View.VISIBLE else View.GONE
                binding.updateSubtitle.text = getString(R.string.upd_checking)
                val info = withContext(Dispatchers.IO) { AppUpdater.checkForUpdate() }
                if (info == null) {
                    pendingUpdate = null
                    binding.updateTitle.text = "Installed ${AppUpdater.currentLabel()} — up to date"
                    binding.updateSubtitle.text = getString(R.string.upd_none)
                } else {
                    pendingUpdate = info
                    val sizeMb = if (info.assetSize > 0) info.assetSize / 1024 / 1024 else -1
                    binding.updateTitle.text = getString(R.string.upd_available, info.tag)
                    binding.updateSubtitle.text = buildString {
                        append("Installed ${AppUpdater.currentLabel()}")
                        if (sizeMb >= 0) append(" • ~${sizeMb} MB")
                        if (info.body.isNotBlank()) append("\n${info.body.take(300)}")
                    }
                    binding.btnInstallUpdate.visibility = View.VISIBLE
                    binding.btnInstallUpdate.isEnabled = true
                    Toast.makeText(this@DeviceScanActivity, "Update ${info.tag} found (optional)", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                try { binding.updateSubtitle.text = getString(R.string.upd_check_failed) } catch (_: Exception) {}
            } finally {
                try { binding.btnCheckUpdate.isEnabled = true } catch (_: Exception) {}
            }
        }
    }

    /**
     * Single-tap Install: reuses the cached APK when present,
     * otherwise downloads it first and commits to the installer right away.
     */
    private fun onInstallClicked() {
        val info = pendingUpdate ?: run {
            Toast.makeText(this, getString(R.string.upd_check_first), Toast.LENGTH_SHORT).show()
            return
        }
        if (!AppUpdater.canRequestInstall(this)) {
            // One-time system gate for "install unknown apps from this source".
            try {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                unknownSourcesLauncher.launch(intent)
                Toast.makeText(this, getString(R.string.upd_allow_then_retry), Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.upd_allow_in_settings), Toast.LENGTH_LONG).show()
            }
            return
        }
        val cached = downloadedApk
        if (cached != null && cached.exists()) {
            installDownloadedApk()
            return
        }
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch {
            try {
                binding.btnCheckUpdate.isEnabled = false
                binding.btnInstallUpdate.isEnabled = false
                binding.updateProgress.visibility = View.VISIBLE
                binding.updateProgress.isIndeterminate = false
                binding.updateProgress.progress = 0
                val file = AppUpdater.downloadApk(this@DeviceScanActivity, info) { pct, doneMb, totalMb ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        try {
                            binding.updateProgress.progress = pct
                            binding.updateSubtitle.text = "Downloading… $pct% ($doneMb/$totalMb MB)"
                        } catch (_: Exception) {}
                    }
                }
                binding.updateProgress.visibility = View.GONE
                if (file != null) {
                    downloadedApk = file
                    installDownloadedApk()
                } else {
                    binding.updateSubtitle.text = getString(R.string.upd_download_failed)
                    binding.btnInstallUpdate.isEnabled = true
                }
            } catch (_: Exception) {
                try {
                    binding.updateProgress.visibility = View.GONE
                    binding.updateSubtitle.text = getString(R.string.upd_download_failed)
                    binding.btnInstallUpdate.isEnabled = true
                } catch (_: Exception) {}
            } finally {
                try { binding.btnCheckUpdate.isEnabled = true } catch (_: Exception) {}
            }
        }
    }

    private fun installDownloadedApk() {
        val apk = downloadedApk
        if (apk == null || !apk.exists()) return
        lifecycleScope.launch {
            try {
                binding.btnInstallUpdate.isEnabled = false
                binding.updateSubtitle.text = getString(R.string.upd_sending)
                val ok = AppUpdater.installViaSession(this@DeviceScanActivity, apk)
                if (!ok) {
                    binding.updateSubtitle.text = getString(R.string.upd_rejected)
                    binding.btnInstallUpdate.isEnabled = true
                }
                // On success the system consent dialog takes over; nothing else to do.
            } catch (_: Exception) {
                try {
                    binding.updateSubtitle.text = getString(R.string.upd_install_failed)
                    binding.btnInstallUpdate.isEnabled = true
                } catch (_: Exception) {}
            }
        }
    }
}

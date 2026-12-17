package com.pockethost.app.ui

import com.pockethost.app.R
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.databinding.ActivityCreateServerBinding
import com.pockethost.app.embedded.EmbeddedPaths
import com.pockethost.core.model.MinecraftLoader
import com.pockethost.core.model.Server
import com.pockethost.core.model.ServerConfig
import com.pockethost.core.model.ServerType
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Creating a server with placement choice: internal, external app storage,
 * or an arbitrary folder (the last one - only with all-files access).
 * Arbitrary Download-type folders without this permission are unavailable as a process
 * work folder on modern Android - a system limitation, not the app’s.
 */
class CreateServerActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "CreateServerActivity"
        private val SAFE_NAME_REGEX = Regex("[^a-zA-Z0-9._-]")
        // RAM slider (activity_create_server.xml): valueFrom=128, valueTo=3072, stepSize=64.
        // BaseSlider.validateValues throws IllegalStateException when value is not
        // valueFrom + k*stepSize (e.g. 2613.0 = totalMem*0.35 - FATAL on MINECRAFT tap).
        const val RAM_MIN = 128f
        const val RAM_MAX = 3072f
        const val RAM_STEP = 64f

        /** Normalizes ANY RAM value to the nearest valid slider step. */
        fun snapRam(value: Float): Float {
            val coerced = value.coerceIn(RAM_MIN, RAM_MAX)
            val steps = ((coerced - RAM_MIN) / RAM_STEP).roundToInt()
            return RAM_MIN + steps * RAM_STEP
        }
    }

    private lateinit var binding: ActivityCreateServerBinding
    private val repository by lazy {
        // Unified safe access (see PocketHostApplication.getRepositoryOrNull).
        com.pockethost.app.PocketHostApplication.getRepositoryOrNull()
            ?: com.pockethost.core.repository.ServerRepository(this@CreateServerActivity)
    }
    private var selectedServerType: ServerType = ServerType.MINECRAFT
    private var selectedStorage = EmbeddedPaths.StorageKind.INTERNAL
    /** Custom-placement root (picked in the file manager). */
    private var customRoot: String? = null
    /** After returning from system settings - open folder picker at once. */
    private var pendingFolderPickAfterSettings = false

    private val folderPickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val path = result.data?.getStringExtra(FileManagerActivity.RESULT_SELECTED_PATH)
            if (!path.isNullOrEmpty()) {
                customRoot = path
                selectedStorage = EmbeddedPaths.StorageKind.CUSTOM
            }
        }
        updateStoragePreview()
    }

    private val writePermLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) openFolderPicker()
        else {
            Snackbar.make(binding.root, getString(R.string.cs_no_perm_folder), Snackbar.LENGTH_LONG).show()
            updateStoragePreview()
        }
    }

    override fun onResume() {
        super.onResume()
        updateStoragePreview()
        if (pendingFolderPickAfterSettings) {
            pendingFolderPickAfterSettings = false
            if (EmbeddedPaths.hasAllFilesAccess(this)) openFolderPicker()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCreateServerBinding.inflate(layoutInflater)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }
        setContentView(binding.root)

        setupToolbar()
        setupRuntimeCards()
        setupMinecraftSettings()
        setupRamSlider()
        setupPortVerify()
        setupDirectorySection()
        setupCreateButton()
        setupCancelButton()

        intent.getStringExtra("server_type")?.let { typeName ->
            try {
                selectedServerType = ServerType.valueOf(typeName)
            } catch (_: Exception) {}
            selectRuntime(selectedServerType)
            // The type was picked in the "Create server" sheet - do not ask again.
            binding.runtimeHeader.visibility = View.GONE
            binding.cardMinecraft.visibility = View.GONE
            binding.cardUbuntu.visibility = View.GONE
        }

        // Built-in terminal generates the command itself - use text (not hint)
        // to avoid overlap of TextInputLayout hint ("Start Command")
        // with EditText hint inside the same layout.
        binding.etStartCommand.isEnabled = false
        binding.etStartCommand.setText(getString(R.string.cs_auto_command))
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(com.pockethost.app.R.string.title_create_server)
    }

    /** Runtime selector cards - same visual language as design, but only REAL backend types. */
    private fun setupRuntimeCards() {
        binding.cardMinecraft.setOnClickListener { selectRuntime(ServerType.MINECRAFT) }
        binding.cardUbuntu.setOnClickListener { selectRuntime(ServerType.UBUNTU_SERVER) }
        selectRuntime(selectedServerType)
    }

    private fun selectRuntime(type: ServerType) {
        selectedServerType = type
        val selectedStroke = androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.primary)
        val idleStroke = androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.outline_variant)
        val selectedBg = androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.surface_high)
        val idleBg = androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.surface_container)
        val selectedCheck = androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.on_primary)
        val mcSelected = type == ServerType.MINECRAFT
        binding.cardMinecraft.strokeColor = if (mcSelected) selectedStroke else idleStroke
        binding.cardMinecraft.strokeWidth = if (mcSelected) 2 else 1
        binding.cardMinecraft.setCardBackgroundColor(if (mcSelected) selectedBg else idleBg)
        binding.checkMinecraft.setBackgroundResource(
            if (mcSelected) com.pockethost.app.R.drawable.bg_check_selected else com.pockethost.app.R.drawable.bg_check_idle
        )
        binding.checkMinecraft.setTextColor(if (mcSelected) selectedCheck else android.graphics.Color.TRANSPARENT)
        binding.cardUbuntu.strokeColor = if (!mcSelected) selectedStroke else idleStroke
        binding.cardUbuntu.strokeWidth = if (!mcSelected) 2 else 1
        binding.cardUbuntu.setCardBackgroundColor(if (!mcSelected) selectedBg else idleBg)
        binding.checkUbuntu.setBackgroundResource(
            if (!mcSelected) com.pockethost.app.R.drawable.bg_check_selected else com.pockethost.app.R.drawable.bg_check_idle
        )
        binding.checkUbuntu.setTextColor(if (!mcSelected) selectedCheck else android.graphics.Color.TRANSPARENT)
        updateDefaultValues()
        updateMinecraftSettingsVisibility()
        updateCreateButtonState()
    }

    private fun setupMinecraftSettings() {
        val j21 = getString(R.string.cs_java21_suffix)
        val versions = listOf(
            "1.21.4 $j21", "1.21.3 $j21", "1.21.1 $j21", "1.21 $j21",
            "1.20.6 $j21", "1.20.4", "1.20.2", "1.20.1", "1.20",
            "1.19.4", "1.19.3", "1.19.2", "1.19",
            "1.18.2", "1.18.1", "1.18",
            "1.17.1", "1.17",
            "1.16.5", "1.12.2", "1.8.9"
        )
        val verAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, versions)
        binding.spinnerMinecraftVersion.setAdapter(verAdapter)
        // Default: the newest version, the one current clients run. It needs
        // Java 21, fetched automatically on the first start (~29 MB,
        // EmbeddedBootstrap.ensureJre21); older versions use the bundled JRE 17.
        binding.spinnerMinecraftVersion.setText(versions.first(), false)

        val loaderAdapter = ArrayAdapter(
            this, android.R.layout.simple_dropdown_item_1line, LOADER_ORDER.map { loaderLabel(it) }
        )
        binding.spinnerMinecraftLoader.setAdapter(loaderAdapter)
        binding.spinnerMinecraftLoader.setText(loaderLabel(MinecraftLoader.PAPER), false)
        binding.spinnerMinecraftLoader.setOnItemClickListener { _, _, pos, _ -> showLoaderHint(LOADER_ORDER[pos]) }

        // Create form: the "applies after restart" note is about existing servers.
        binding.mcSettings.tvSettingsHint.visibility = View.GONE

        // Live render distance: live caption under the slider
        binding.mcSettings.tvViewDistance.text = viewDistanceLabel(binding.mcSettings.sliderViewDistance.value.toInt())
        binding.mcSettings.sliderViewDistance.addOnChangeListener { _, value, _ ->
            binding.mcSettings.tvViewDistance.text = viewDistanceLabel(value.toInt())
        }

        // Device memory (not app heap!): a child java process has its own heap.
        fun deviceTotalMb(): Int {
            return try {
                val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
                val mi = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                (mi.totalMem / 1024 / 1024).toInt().coerceAtLeast(1024)
            } catch (_: Exception) {
                (Runtime.getRuntime().maxMemory() / 1024 / 1024).toInt().coerceAtLeast(1024)
            }
        }
        val totalMb = deviceTotalMb()
        val recommendedMax = (totalMb * 0.35).toInt().coerceIn(512, 3072)
        val recommendedMin = (recommendedMax * 0.5).toInt().coerceAtLeast(256)
        // Round the default to a valid slider step (128 + k*64), otherwise FATAL 2613.
        val snappedRecommended = snapRam(recommendedMax.toFloat()).toInt()
        binding.etMaxMemory.setText(snappedRecommended.toString())
        binding.etMinMemory.setText(recommendedMin.toString())
        binding.tvRamHost.text = getString(R.string.cs_ram_host, (totalMb / 1024).toInt(), snappedRecommended.toInt())
        binding.tvRamValue.text = getString(R.string.unit_mb_fmt, snappedRecommended.toString())
        setRamSliderSafe(snappedRecommended.toFloat())

        binding.btnUseMaxResources.setOnClickListener {
            val total = deviceTotalMb()
            // Cap at slider max (3072): higher heaps OOM on phones
            // (tested 2624M already triggers "Can't keep up" on 7.6GB devices).
            val maxAllowed = (total * 0.5).toInt().coerceIn(512, 3072)
            val minAllowed = (maxAllowed * 0.5).toInt().coerceAtLeast(256)
            binding.etMaxMemory.setText(maxAllowed.toString())
            binding.etMinMemory.setText(minAllowed.toString())
            binding.tvRamValue.text = getString(R.string.unit_mb_fmt, maxAllowed.toString())
            // et stays exact for backend (JVM accepts any MB),
            // slider is only snapped+coerced preview (valueTo=3072, step 64).
            setRamSliderSafe(maxAllowed.toFloat())
            Snackbar.make(binding.root, getString(R.string.cs_ram_share, maxAllowed, total), Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * Safe programmatic RAM-slider set.
     * coerceIn + snapToStep before set, runCatching + Log.w - NEVER throws,
     * ANY RAM value (128..deviceMem) is normalized.
     */
    private fun setRamSliderSafe(valueMb: Float) {
        val snapped = snapRam(valueMb)
        try {
            binding.sliderRam.value = snapped
        } catch (e: IllegalStateException) {
            Log.w(TAG, "setRamSliderSafe fallback: $valueMb -> $snapped", e)
            runCatching {
                binding.sliderRam.valueFrom = RAM_MIN
                binding.sliderRam.valueTo = RAM_MAX
                binding.sliderRam.stepSize = RAM_STEP
                binding.sliderRam.value = snapped
            }
        }
    }

    /** Two-way sync between RAM slider (design) and Max Memory field (backend value). */
    private var syncingRam = false

    private fun setupRamSlider() {
        binding.sliderRam.addOnChangeListener { _, value, _ ->
            if (syncingRam) return@addOnChangeListener
            syncingRam = true
            try {
                binding.etMaxMemory.setText(value.toInt().toString())
                // Min heap is not shown any more: keep it at half of max.
                binding.etMinMemory.setText((value.toInt() / 2).coerceAtLeast(128).toString())
                binding.tvRamValue.text = getString(R.string.unit_mb_fmt, value.toInt().toString())
            } finally {
                syncingRam = false
            }
        }
        binding.etMaxMemory.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (syncingRam) return
                val v = s?.toString()?.toIntOrNull() ?: return
                if (v in 128..3072) {
                    syncingRam = true
                    try {
                        // Manual input may not be a multiple of 64 (e.g. 2613) - snap before set.
                        setRamSliderSafe(v.toFloat())
                        binding.tvRamValue.text = getString(R.string.unit_mb_fmt, v.toString())
                    } finally {
                        syncingRam = false
                    }
                }
            }
        })
    }

    /** Real port availability check via NetworkUtils (same check ServerService uses). */
    private fun setupPortVerify() {
        binding.btnVerifyPort.setOnClickListener {
            val port = binding.etPort.text?.toString()?.trim()?.toIntOrNull()
            if (port == null || port !in 1..65535) {
                binding.tvPortStatus.visibility = View.VISIBLE
                binding.tvPortStatus.text = getString(R.string.cs_bad_port_range)
                binding.tvPortStatus.setTextColor(
                    androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.badge_error_fg)
                )
                return@setOnClickListener
            }
            binding.tvPortStatus.visibility = View.VISIBLE
            val free = try {
                com.pockethost.core.util.NetworkUtils.isPortAvailable(port)
            } catch (_: Exception) { true }
            if (free) {
                binding.tvPortStatus.text = getString(R.string.cs_port_free, port)
                binding.tvPortStatus.setTextColor(
                    androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.tertiary)
                )
            } else {
                binding.tvPortStatus.text = getString(R.string.cs_port_busy, port)
                binding.tvPortStatus.setTextColor(
                    androidx.core.content.ContextCompat.getColor(this, com.pockethost.app.R.color.badge_error_fg)
                )
            }
        }
    }

    private fun setupCancelButton() {
        binding.btnCancel.setOnClickListener { finish() }
    }

    private fun setupDirectorySection() {
        // Placement choice: internal or app-external storage (no permissions).
        // Server folder inside is created automatically.
        binding.etWorkingDir.isEnabled = false
        binding.etWorkingDir.isFocusable = false
        binding.etWorkingDir.isClickable = false
        binding.btnBrowseDirectory.visibility = View.VISIBLE
        binding.btnBrowseDirectory.setOnClickListener { showStoragePicker() }
        updateStoragePreview()
        binding.btnCreate.isEnabled = false
        binding.etServerName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { updateCreateButtonState() }
        })
        binding.etPort.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { updateCreateButtonState() }
        })
        updateCreateButtonState()
    }

    private fun viewDistanceLabel(chunks: Int): String =
        getString(R.string.chunks_fmt, chunks)

    private fun storageShortName(kind: EmbeddedPaths.StorageKind): String = when (kind) {
        EmbeddedPaths.StorageKind.EXTERNAL -> getString(R.string.cs_loc_external)
        EmbeddedPaths.StorageKind.CUSTOM -> getString(R.string.cs_loc_custom)
        else -> getString(R.string.cs_loc_internal)
    }

    private fun formatFree(bytes: Long): String {
        if (bytes < 0) return getString(R.string.cs_unknown)
        val gb = bytes / 1024.0 / 1024.0 / 1024.0
        return if (gb >= 1) getString(R.string.unit_gb_fmt, String.format(java.util.Locale.getDefault(), "%.1f", gb))
        else getString(R.string.unit_mb_fmt, (bytes / 1024 / 1024).toString())
    }

    private fun storageRootPath(kind: EmbeddedPaths.StorageKind): String {
        return try {
            if (kind == EmbeddedPaths.StorageKind.EXTERNAL) {
                EmbeddedPaths.externalServersRoot(this)?.absolutePath ?: getString(R.string.cs_unavailable)
            } else {
                EmbeddedPaths.serversRoot(this).absolutePath
            }
        } catch (_: Exception) { "?" }
    }

    private fun updateStoragePreview() {
        if (!::binding.isInitialized) return
        val rootText: String
        val freeText: String
        val label: String
        when (selectedStorage) {
            EmbeddedPaths.StorageKind.EXTERNAL -> {
                rootText = storageRootPath(EmbeddedPaths.StorageKind.EXTERNAL) + "/<auto>"
                freeText = formatFree(EmbeddedPaths.freeBytes(this, EmbeddedPaths.StorageKind.EXTERNAL))
                label = getString(R.string.cs_loc_external)
            }
            EmbeddedPaths.StorageKind.CUSTOM -> {
                val root = customRoot
                if (root.isNullOrEmpty()) {
                    rootText = getString(R.string.cs_folder_not_picked)
                    freeText = "—"
                } else {
                    rootText = "$root/" + getString(R.string.cs_server_name_placeholder)
                    freeText = formatFree(freeOfPath(root))
                }
                label = getString(R.string.cs_loc_custom)
            }
            else -> {
                rootText = storageRootPath(EmbeddedPaths.StorageKind.INTERNAL) + "/<auto>"
                freeText = formatFree(EmbeddedPaths.freeBytes(this, EmbeddedPaths.StorageKind.INTERNAL))
                label = getString(R.string.cs_loc_internal)
            }
        }
        binding.etWorkingDir.setText(getString(R.string.cs_dir_free, rootText, freeText))
        // The app's own folders are an internal path nobody needs to read;
        // show where + how much is free, and the path only for a picked folder.
        binding.workingDirLayout.visibility =
            if (selectedStorage == EmbeddedPaths.StorageKind.CUSTOM) View.VISIBLE else View.GONE
        binding.btnBrowseDirectory.text = getString(R.string.cs_location_free, label, freeText)
    }

    private fun freeOfPath(path: String): Long {
        return try { android.os.StatFs(path).availableBytes } catch (_: Exception) { -1 }
    }

    private fun showStoragePicker() {
        val kinds = mutableListOf<EmbeddedPaths.StorageKind>()
        val items = mutableListOf<String>()
        kinds.add(EmbeddedPaths.StorageKind.INTERNAL)
        items.add(
            getString(R.string.cs_opt_internal, formatFree(EmbeddedPaths.freeBytes(this, EmbeddedPaths.StorageKind.INTERNAL))) + "\n" +
                storageRootPath(EmbeddedPaths.StorageKind.INTERNAL)
        )
        val notes = mutableListOf<String>()
        val extRoot = try { EmbeddedPaths.externalServersRoot(this) } catch (_: Exception) { null }
        if (extRoot != null) {
            kinds.add(EmbeddedPaths.StorageKind.EXTERNAL)
            items.add(
                getString(R.string.cs_opt_external, formatFree(EmbeddedPaths.freeBytes(this, EmbeddedPaths.StorageKind.EXTERNAL))) + "\n" +
                    extRoot.absolutePath
            )
        } else {
            notes.add(getString(R.string.cs_no_external))
        }
        kinds.add(EmbeddedPaths.StorageKind.CUSTOM)
        items.add(
            getString(R.string.cs_opt_custom) + "\n" +
                (customRoot ?: getString(R.string.cs_custom_example))
        )
        if (!EmbeddedPaths.hasAllFilesAccess(this) &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
        ) {
            notes.add(getString(R.string.cs_custom_needs_access))
        }
        val checked = kinds.indexOf(selectedStorage).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.cs_location_title))
            .setMessage(if (notes.isEmpty()) null else notes.joinToString("\n\n"))
            .setSingleChoiceItems(items.toTypedArray(), checked) { d, which ->
                val picked = kinds[which]
                d.dismiss()
                if (picked == EmbeddedPaths.StorageKind.CUSTOM) onCustomFolderPick()
                else {
                    selectedStorage = picked
                    updateStoragePreview()
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun onCustomFolderPick() {
        if (EmbeddedPaths.hasAllFilesAccess(this)) {
            openFolderPicker()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.cs_files_access))
                .setMessage(getString(R.string.cs_files_access_msg))
                .setPositiveButton(getString(R.string.cs_open_settings)) { _, _ ->
                    pendingFolderPickAfterSettings = true
                    openAllFilesSettings()
                }
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .show()
        } else {
            writePermLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun openAllFilesSettings() {
        for (intent in EmbeddedPaths.allFilesAccessIntents(this)) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {}
        }
        pendingFolderPickAfterSettings = false
        Snackbar.make(binding.root, getString(R.string.cs_settings_failed), Snackbar.LENGTH_LONG).show()
    }

    // H4: getExternalStorageDirectory deprecated - here only the start folder for picker.
    // TODO: migrate folder picking to SAF (ACTION_OPEN_DOCUMENT_TREE) / MediaStore.
    @Suppress("DEPRECATION")
    private fun openFolderPicker() {
        val startDir = customRoot?.let {
            try {
                File(it).takeIf { f -> f.isDirectory }?.absolutePath
                    ?: File(it).parent
            } catch (_: Exception) { null }
        } ?: try {
            android.os.Environment.getExternalStorageDirectory().absolutePath
        } catch (_: Exception) {
            "/storage/emulated/0"
        }
        folderPickerLauncher.launch(FileManagerActivity.createSelectIntent(this, startDir))
    }

    /**
     * Target folder + URI + display for the new server.
     * null = reason already shown via Snackbar.
     */
    private fun resolveTargetDir(serverId: String, serverName: String): Triple<File, String, String>? {
        if (selectedStorage == EmbeddedPaths.StorageKind.CUSTOM) {
            val rootPath = customRoot
            if (rootPath.isNullOrEmpty()) {
                Snackbar.make(binding.root, getString(R.string.cs_pick_folder_first), Snackbar.LENGTH_LONG).show()
                return null
            }
            if (!EmbeddedPaths.hasAllFilesAccess(this)) {
                Snackbar.make(binding.root, getString(R.string.cs_no_folder_access), Snackbar.LENGTH_LONG).show()
                return null
            }
            val root = File(rootPath)
            if (!root.isDirectory) {
                Snackbar.make(binding.root, getString(R.string.cs_folder_not_found, rootPath), Snackbar.LENGTH_LONG).show()
                return null
            }
            // Subfolder by server name, on collision - with suffix. Never touch a foreign non-empty folder.
            val base = serverName.replace(SAFE_NAME_REGEX, "_").take(48).ifEmpty { "server" }
            var dir = File(root, base)
            var i = 2
            while (dir.exists() && dir.list()?.isNotEmpty() == true && i < 100) {
                dir = File(root, "$base-$i")
                i++
            }
            if (EmbeddedPaths.prepareCustomDir(dir.absolutePath) == null) {
                Snackbar.make(binding.root, getString(R.string.cs_folder_not_writable, dir.absolutePath), Snackbar.LENGTH_LONG).show()
                return null
            }
            val abs = dir.absolutePath
            return Triple(dir, abs, abs)
        }
        val dir = try {
            EmbeddedPaths.serverDir(this, serverId, selectedStorage).apply { mkdirs() }
        } catch (e: Exception) {
            Snackbar.make(binding.root, getString(R.string.cs_folder_create_failed, e.message ?: ""), Snackbar.LENGTH_LONG).show()
            return null
        }
        if (!dir.exists() || !dir.canWrite()) {
            Snackbar.make(binding.root, getString(R.string.cs_storage_not_writable), Snackbar.LENGTH_LONG).show()
            return null
        }
        val uri = EmbeddedPaths.storageUri(serverId, selectedStorage)
        return Triple(dir, uri, EmbeddedPaths.displayPath(this, serverId, selectedStorage))
    }

    private fun updateCreateButtonState() {
        val nameValid = binding.etServerName.text?.toString()?.trim()?.isNotEmpty() == true
        // Ubuntu shell/proot binds no port, so the field is hidden and skipped.
        val portValid = selectedServerType == ServerType.UBUNTU_SERVER ||
            binding.etPort.text?.toString()?.trim()?.toIntOrNull()?.let { it in 1..65535 } == true
        // Minecraft: the owner must accept the EULA themselves.
        val eulaOk = selectedServerType != ServerType.MINECRAFT || binding.cbEula.isChecked
        binding.btnCreate.isEnabled = nameValid && portValid && eulaOk
    }

    private fun updateMinecraftSettingsVisibility() {
        val isMinecraft = selectedServerType == ServerType.MINECRAFT
        binding.minecraftSettings.visibility = if (isMinecraft) View.VISIBLE else View.GONE
        // No listener port for Ubuntu: hide the whole row, keep stored default 22.
        binding.portRow.visibility = if (isMinecraft) View.VISIBLE else View.GONE
        if (!isMinecraft) binding.tvPortStatus.visibility = View.GONE
    }

    private fun updateDefaultValues() {
        when (selectedServerType) {
            ServerType.MINECRAFT -> {
                if (binding.etPort.text.isNullOrEmpty()) binding.etPort.setText("25565")
                binding.etStartCommand.setText(getString(R.string.cs_auto_command))
            }
            ServerType.UBUNTU_SERVER -> {
                if (binding.etPort.text.isNullOrEmpty()) binding.etPort.setText("22")
                binding.etStartCommand.setText(getString(R.string.cs_auto_command_ubuntu))
            }
        }
        updateCreateButtonState()
    }

    private fun setupCreateButton() {
        binding.btnCreate.setOnClickListener { createServer() }
        binding.cbEula.setOnCheckedChangeListener { _, _ -> updateCreateButtonState() }
        binding.tvEulaLink.setOnClickListener {
            try {
                startActivity(
                    android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(getString(com.pockethost.app.R.string.eula_url))
                    )
                )
            } catch (_: Exception) {
                Snackbar.make(binding.root, getString(com.pockethost.app.R.string.eula_url), Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun createServer() {
        val name = binding.etServerName.text.toString().trim()
        if (selectedServerType == ServerType.UBUNTU_SERVER) {
            if (name.isEmpty()) {
                Snackbar.make(binding.root, getString(R.string.cs_enter_name), Snackbar.LENGTH_SHORT).show(); return
            }
            proceedCreateGeneric(name, 22)
            return
        }
        val portStr = binding.etPort.text.toString().trim()
        if (name.isEmpty()) {
            Snackbar.make(binding.root, getString(R.string.cs_enter_name), Snackbar.LENGTH_SHORT).show(); return
        }
        val port = portStr.toIntOrNull()
        if (port == null || port !in 1..65535) {
            Snackbar.make(binding.root, getString(R.string.cs_bad_port), Snackbar.LENGTH_SHORT).show(); return
        }
        if (selectedServerType == ServerType.MINECRAFT && !binding.cbEula.isChecked) {
            Snackbar.make(binding.root, getString(R.string.cs_accept_eula), Snackbar.LENGTH_SHORT).show(); return
        }
        if (selectedServerType == ServerType.MINECRAFT) {
            val loaderText = try { binding.spinnerMinecraftLoader.text.toString() } catch (_: Exception) { "" }
            val loader = loaderFromLabel(loaderText)
            val rawVersion = try { binding.spinnerMinecraftVersion.text.toString() } catch (_: Exception) { "1.21.4" }
            val version = parseMinecraftVersion(rawVersion)
            if (needsOwnJar(loader)) {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.cs_manual_title))
                    .setMessage(getString(R.string.cs_manual_msg, loaderName(loader), manualJarFor(loader)))
                    .setPositiveButton(getString(R.string.cs_continue)) { _, _ -> proceedCreateMinecraft(name, port) }
                    .setNegativeButton(getString(R.string.ui_cancel)) { d, _ -> d.dismiss() }
                    .show()
                return
            }
            if (needsJava21(version)) {
                android.widget.Toast.makeText(this, getString(com.pockethost.app.R.string.java21_auto, version), android.widget.Toast.LENGTH_LONG).show()
            }
            proceedCreateMinecraft(name, port)
        } else {
            proceedCreateGeneric(name, port)
        }
    }

    /** Strips UI suffixes like "1.21.4 (needs JRE 21)" -> "1.21.4". */
    private fun parseMinecraftVersion(raw: String): String =
        raw.substringBefore(" ").substringBefore("(").trim().ifEmpty { "1.21.4" }

    private fun needsJava21(version: String): Boolean {
        return try {
            val v = version.trim().removePrefix("v")
            val parts = v.split(".", "-", "_")
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
            if (major > 1) true else if (minor > 20) true else minor == 20 && patch >= 5
        } catch (_: Exception) { false }
    }

    /** Cores PocketHost downloads itself first, then the ones that need your own jar. */
    private val LOADER_ORDER = listOf(
        MinecraftLoader.PAPER, MinecraftLoader.PURPUR, MinecraftLoader.FABRIC, MinecraftLoader.VANILLA,
        MinecraftLoader.SPIGOT, MinecraftLoader.BUKKIT, MinecraftLoader.FORGE, MinecraftLoader.NEOFORGE
    )

    private fun needsOwnJar(loader: MinecraftLoader) = loader == MinecraftLoader.SPIGOT ||
        loader == MinecraftLoader.BUKKIT || loader == MinecraftLoader.FORGE || loader == MinecraftLoader.NEOFORGE

    private fun loaderName(loader: MinecraftLoader): String = when (loader) {
        MinecraftLoader.PAPER -> "Paper"
        MinecraftLoader.PURPUR -> "Purpur"
        MinecraftLoader.FABRIC -> "Fabric"
        MinecraftLoader.VANILLA -> "Vanilla"
        MinecraftLoader.SPIGOT -> "Spigot"
        MinecraftLoader.BUKKIT -> "CraftBukkit"
        MinecraftLoader.FORGE -> "Forge"
        MinecraftLoader.NEOFORGE -> "NeoForge"
    }

    private fun loaderLabel(loader: MinecraftLoader): String =
        if (needsOwnJar(loader)) getString(R.string.cs_loader_own_jar, loaderName(loader)) else loaderName(loader)

    private fun loaderFromLabel(label: String): MinecraftLoader =
        LOADER_ORDER.firstOrNull { loaderLabel(it) == label } ?: MinecraftLoader.PAPER

    private fun showLoaderHint(loader: MinecraftLoader) {
        binding.tvLoaderHint.visibility = if (needsOwnJar(loader)) View.VISIBLE else View.GONE
        if (needsOwnJar(loader)) {
            binding.tvLoaderHint.text = getString(R.string.cs_loader_hint, loaderName(loader), manualJarFor(loader))
        }
    }

    private fun manualJarFor(loader: MinecraftLoader): String = when (loader) {
        MinecraftLoader.SPIGOT -> "spigot.jar"
        MinecraftLoader.BUKKIT -> "craftbukkit.jar"
        MinecraftLoader.FORGE -> "forge.jar"
        MinecraftLoader.NEOFORGE -> "neoforge.jar"
        else -> "server.jar"
    }

    private fun proceedCreateMinecraft(name: String, port: Int) {
        val maxMemory = binding.etMaxMemory.text.toString().toIntOrNull()?.coerceIn(128, 3072) ?: 1024
        val minMemory = binding.etMinMemory.text.toString().toIntOrNull()?.coerceIn(128, 3072) ?: 512
        val version = parseMinecraftVersion(try { binding.spinnerMinecraftVersion.text.toString() } catch (_: Exception) { "1.21.4" })
        val loaderText = try { binding.spinnerMinecraftLoader.text.toString() } catch (_: Exception) { "" }
        val loader = loaderFromLabel(loaderText)

        // Cracked = license check disabled (online-mode=false).
        // Render distance 2..32 chunks, default 10.
        val allowPirate = binding.mcSettings.switchPirate.isChecked
        val viewDistance = binding.mcSettings.sliderViewDistance.value.toInt().coerceIn(2, 32)

        binding.btnCreate.isEnabled = false
        binding.btnCreate.text = getString(R.string.cs_creating)

        val serverId = UUID.randomUUID().toString()
        val target = resolveTargetDir(serverId, name) ?: run {
            binding.btnCreate.isEnabled = true
            binding.btnCreate.text = getString(com.pockethost.app.R.string.create_server)
            return
        }
        val (dir, storageUri, display) = target

        val config = ServerConfig(
            startCommand = "",
            maxMemory = maxMemory,
            minMemory = minMemory,
            minecraftVersion = version,
            minecraftLoader = loader,
            onlineMode = !allowPirate,
            viewDistance = viewDistance,
            eulaAccepted = binding.cbEula.isChecked
        )
        val server = Server(
            id = serverId,
            name = name,
            type = ServerType.MINECRAFT,
            port = port,
            workingDirectory = storageUri,
            workDirUri = storageUri,
            displayPath = display,
            termuxPath = dir.absolutePath,
            config = config
        )

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // The owner ticked "I agree" (Create is disabled otherwise).
                File(dir, "eula.txt").writeText(com.pockethost.plugins.minecraft.MinecraftServerManager.eulaText(accepted = config.eulaAccepted == true))
                val online = !allowPirate
                val props = """
                    server-port=$port
                    max-players=20
                    gamemode=survival
                    difficulty=normal
                    pvp=true
                    online-mode=$online
                    enforce-secure-profile=$online
                    motd=A Minecraft Server - $name
                    view-distance=$viewDistance
                    simulation-distance=$viewDistance
                    spawn-protection=16
                    enable-command-block=false
                    allow-flight=false
                    white-list=false
                    enforce-whitelist=false
                """.trimIndent()
                File(dir, "server.properties").writeText(props)
                File(dir, "server.log").createNewFile()
            } catch (_: Exception) {}

            withContext(Dispatchers.Main) {
                lifecycleScope.launch {
                    repository.createServer(server)
                    Snackbar.make(binding.root, getString(R.string.cs_created_mc, name, version, loader.toString()), Snackbar.LENGTH_LONG).show()
                    showProvisionDialog(server, dir)
                }
            }
        }
    }

    private fun showProvisionDialog(server: Server, dir: File) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.cs_dl_title))
            .setMessage(getString(R.string.cs_dl_msg, server.config.minecraftLoader.toString(), server.config.minecraftVersion.toString()))
            .setPositiveButton(getString(R.string.cs_download)) { d, _ ->
                d.dismiss()
                startProvisioning(server, dir)
            }
            .setNegativeButton(getString(R.string.cs_later)) { d, _ ->
                d.dismiss()
                finish()
            }
            .setCancelable(false)
            .create()
        dialog.show()
    }

    private fun startProvisioning(server: Server, dir: File) {
        val progressDialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.cs_downloading))
            .setMessage(getString(R.string.cs_preparing, server.config.minecraftLoader.toString(), server.config.minecraftVersion.toString()))
            .setCancelable(false)
            .create()
        progressDialog.show()
        lifecycleScope.launch {
            val logLines = mutableListOf<String>()
            var lastMsg = ""
            val ok = try {
                provisionInternal(server, dir) { msg ->
                    lastMsg = msg
                    logLines.add(msg)
                    if (logLines.size > 30) logLines.removeAt(0)
                    runOnUiThread { progressDialog.setMessage(logLines.takeLast(8).joinToString("\n")) }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { progressDialog.setMessage(getString(R.string.cs_error, e.message ?: "")) }
                false
            }
            progressDialog.dismiss()
            binding.btnCreate.isEnabled = true
            binding.btnCreate.text = getString(com.pockethost.app.R.string.create_server)
            if (ok) {
                Snackbar.make(binding.root, getString(R.string.cs_ready), Snackbar.LENGTH_LONG).show()
                kotlinx.coroutines.delay(1200)
                finish()
            } else {
                val details = if (logLines.isNotEmpty()) logLines.takeLast(10).joinToString("\n") else lastMsg.ifEmpty { getString(R.string.cs_unknown_error) }
                AlertDialog.Builder(this@CreateServerActivity)
                    .setTitle(getString(R.string.cs_dl_error))
                    .setMessage(getString(R.string.cs_dl_error_msg, details))
                    .setPositiveButton("OK") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private suspend fun provisionInternal(server: Server, dir: File, log: (String) -> Unit): Boolean {
        return try {
            val rawVersion = server.config.minecraftVersion ?: "1.20.4"
            val version = rawVersion.substringBefore(" ").substringBefore("(").trim().ifEmpty { "1.21.4" }
            val loader = server.config.minecraftLoader ?: MinecraftLoader.PAPER
            val manager = com.pockethost.plugins.minecraft.MinecraftServerManager(dir.parent ?: dir.absolutePath)
            manager.provisionIfNeeded(dir.absolutePath, version, loader, server.config.maxMemory, server.config.minMemory, server.port, server.config.eulaAccepted == true, log)
        } catch (e: Exception) {
            log("Provision exception: ${e.message}")
            false
        }
    }

    private fun proceedCreateGeneric(name: String, port: Int) {
        binding.btnCreate.isEnabled = false
        val serverId = UUID.randomUUID().toString()
        val target = resolveTargetDir(serverId, name) ?: run {
            binding.btnCreate.isEnabled = true
            return
        }
        val (dir, storageUri, display) = target
        try { File(dir, "server.log").createNewFile() } catch (_: Exception) {}
        val config = ServerConfig(startCommand = "sh -i")
        val server = Server(
            id = serverId,
            name = name,
            type = ServerType.UBUNTU_SERVER,
            port = port,
            workingDirectory = storageUri,
            workDirUri = storageUri,
            displayPath = display,
            termuxPath = dir.absolutePath,
            config = config
        )
        lifecycleScope.launch {
            repository.createServer(server)
            Snackbar.make(binding.root, getString(R.string.cs_created_generic), Snackbar.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressed()
        return true
    }
}

package com.pockethost.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.R
import com.pockethost.app.databinding.ActivityFileEditorBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Plain-text editor for server files (server.properties, configs, whitelist...).
 * Only local files that look like text and fit [MAX_BYTES] are opened here;
 * FileManagerActivity keeps its read-only viewer for everything else.
 */
class FileEditorActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_PATH = "path"
        const val MAX_BYTES = 1024 * 1024L

        fun intent(context: Context, file: File): Intent =
            Intent(context, FileEditorActivity::class.java).putExtra(EXTRA_PATH, file.absolutePath)

        /** Text = small enough and no NUL byte in the first 8 KB. */
        fun isEditableText(file: File): Boolean {
            if (!file.isFile || file.length() > MAX_BYTES) return false
            return try {
                file.inputStream().use { input ->
                    val buf = ByteArray(8192)
                    val n = input.read(buf)
                    (0 until maxOf(n, 0)).none { buf[it] == 0.toByte() }
                }
            } catch (_: Exception) { false }
        }
    }

    private lateinit var binding: ActivityFileEditorBinding
    private lateinit var file: File
    private var savedText: String = ""
    private var loaded = false
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) { finish(); return }
        file = File(path)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = file.name
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        // The app theme's font wins over android:fontFamily on EditText; set the
        // monospace font in code so config columns line up.
        try { binding.editor.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.jetbrains_mono_family) } catch (_: Exception) {}
        binding.editor.isEnabled = false
        binding.editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = updateDirtyState()
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isDirty()) askToSave() else finish()
            }
        })

        // Restore after rotation: keep the user's edits, re-read only the baseline.
        val restored = savedInstanceState?.getString("text")
        load(restored)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (loaded) outState.putString("text", binding.editor.text.toString())
    }

    private fun load(restoredText: String?) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try { file.readText(Charsets.UTF_8) } catch (_: Exception) { null }
            }
            if (text == null) {
                Toast.makeText(this@FileEditorActivity, getString(R.string.ed_read_failed), Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            savedText = text
            binding.editor.setText(restoredText ?: text)
            binding.editor.isEnabled = true
            loaded = true
            updateDirtyState()
        }
    }

    private fun isDirty(): Boolean = loaded && binding.editor.text.toString() != savedText

    private var shownDirty: Boolean? = null

    private fun updateDirtyState() {
        val dirty = isDirty()
        if (dirty == shownDirty) return // comparing is cheap; menu/toolbar redraw only on change
        shownDirty = dirty
        supportActionBar?.subtitle = if (dirty) getString(R.string.ed_modified) else null
        invalidateOptionsMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_file_editor, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_save)?.let {
            val on = isDirty() && !saving
            it.isEnabled = on
            it.icon?.alpha = if (on) 255 else 90
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_save) { save(closeAfter = false); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun save(closeAfter: Boolean) {
        if (saving) return
        saving = true
        invalidateOptionsMenu()
        val text = binding.editor.text.toString()
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                // Write next to the file, then rename: a crash mid-write never
                // leaves a half-written config behind.
                try {
                    val tmp = File(file.parentFile, ".${file.name}.pockethost-tmp")
                    tmp.writeText(text, Charsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        file.writeText(text, Charsets.UTF_8)
                        tmp.delete()
                    }
                    true
                } catch (_: Exception) { false }
            }
            saving = false
            if (ok) {
                savedText = text
                Toast.makeText(this@FileEditorActivity, getString(R.string.ed_saved), Toast.LENGTH_SHORT).show()
                if (closeAfter) { finish(); return@launch }
            } else {
                Toast.makeText(this@FileEditorActivity, getString(R.string.ed_save_failed), Toast.LENGTH_LONG).show()
            }
            updateDirtyState()
        }
    }

    private fun askToSave() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_unsaved_title))
            .setMessage(getString(R.string.ed_unsaved_msg, file.name))
            .setPositiveButton(getString(R.string.ed_save)) { _, _ -> save(closeAfter = true) }
            .setNegativeButton(getString(R.string.ed_discard)) { _, _ -> finish() }
            .setNeutralButton(getString(R.string.ui_cancel), null)
            .show()
    }
}

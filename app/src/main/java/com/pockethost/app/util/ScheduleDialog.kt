package com.pockethost.app.util

import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pockethost.app.R
import com.pockethost.core.model.Server
import com.pockethost.core.repository.ServerRepository
import com.pockethost.core.schedule.ServerSchedule
import kotlinx.coroutines.launch

/**
 * Per-server automation: scheduled backups and restarts, crash alerts and
 * restart-after-crash. Saved in ServerConfig; ServerService applies it
 * while the server runs (changes take effect on the next check, ~5 s).
 */
object ScheduleDialog {

    fun show(activity: AppCompatActivity, server: Server, repository: ServerRepository) {
        val cfg = server.config
        val pad = (16 * activity.resources.displayMetrics.density).toInt()

        fun label(text: String) = TextView(activity).apply {
            this.text = text
            setPadding(0, pad / 2, 0, 0)
        }

        fun hoursSpinner(choices: List<Int>, current: Int?): Spinner = Spinner(activity).apply {
            val labels = choices.map { if (it == 0) activity.getString(R.string.schedule_off) else activity.getString(R.string.schedule_every_hours, it) }
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(choices.indexOf(current ?: 0).coerceAtLeast(0))
        }

        val backupSpinner = hoursSpinner(ServerSchedule.BACKUP_CHOICES, cfg.autoBackupHours)
        val keepChoices = listOf(3, 5, 10, 20)
        val keepSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, keepChoices.map { activity.getString(R.string.schedule_keep, it) })
            setSelection(keepChoices.indexOf(cfg.effectiveBackupsToKeep).coerceAtLeast(1))
        }
        // "Keep N copies" only matters while automatic backups are on.
        fun syncKeep() {
            val on = ServerSchedule.BACKUP_CHOICES[backupSpinner.selectedItemPosition] != 0
            keepSpinner.isEnabled = on
            keepSpinner.alpha = if (on) 1f else 0.38f
        }
        syncKeep()
        backupSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) = syncKeep()
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        val restartSpinner = hoursSpinner(ServerSchedule.RESTART_CHOICES, cfg.autoRestartHours)
        val crashRestart = CheckBox(activity).apply {
            text = activity.getString(R.string.schedule_crash_restart)
            isChecked = cfg.restartOnCrash == true
        }
        val alerts = CheckBox(activity).apply {
            text = activity.getString(R.string.schedule_crash_alerts)
            isChecked = cfg.effectiveCrashAlerts
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(label(activity.getString(R.string.schedule_backup_label)))
            addView(backupSpinner)
            addView(keepSpinner)
            addView(label(activity.getString(R.string.schedule_restart_label)))
            addView(restartSpinner)
            addView(crashRestart)
            addView(alerts)
        }

        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.schedule_title, server.name))
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton(R.string.save) { _, _ ->
                activity.lifecycleScope.launch {
                    try {
                        val latest = repository.getByIdOnce(server.id) ?: server
                        repository.updateServer(
                            latest.copy(
                                config = latest.config.copy(
                                    autoBackupHours = ServerSchedule.BACKUP_CHOICES[backupSpinner.selectedItemPosition],
                                    backupsToKeep = keepChoices[keepSpinner.selectedItemPosition],
                                    autoRestartHours = ServerSchedule.RESTART_CHOICES[restartSpinner.selectedItemPosition],
                                    restartOnCrash = crashRestart.isChecked,
                                    crashAlerts = alerts.isChecked
                                )
                            )
                        )
                        Toast.makeText(activity, R.string.schedule_saved, Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(activity, activity.getString(R.string.save_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

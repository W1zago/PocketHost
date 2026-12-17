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
            val labels = choices.map { if (it == 0) "Off" else "Every $it h" }
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(choices.indexOf(current ?: 0).coerceAtLeast(0))
        }

        val backupSpinner = hoursSpinner(ServerSchedule.BACKUP_CHOICES, cfg.autoBackupHours)
        val keepChoices = listOf(3, 5, 10, 20)
        val keepSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, keepChoices.map { "Keep $it backups" })
            setSelection(keepChoices.indexOf(cfg.effectiveBackupsToKeep).coerceAtLeast(1))
        }
        val restartSpinner = hoursSpinner(ServerSchedule.RESTART_CHOICES, cfg.autoRestartHours)
        val crashRestart = CheckBox(activity).apply {
            text = "Restart automatically if it crashes"
            isChecked = cfg.restartOnCrash == true
        }
        val alerts = CheckBox(activity).apply {
            text = "Notify me when it stops unexpectedly"
            isChecked = cfg.effectiveCrashAlerts
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(label("Automatic backup (while running)"))
            addView(backupSpinner)
            addView(keepSpinner)
            addView(label("Scheduled restart (players are warned 1 min before)"))
            addView(restartSpinner)
            addView(crashRestart)
            addView(alerts)
        }

        AlertDialog.Builder(activity)
            .setTitle("Schedule - ${server.name}")
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton("Save") { _, _ ->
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
                        Toast.makeText(activity, "Schedule saved", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

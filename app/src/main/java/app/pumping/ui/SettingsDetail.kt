package app.pumping.ui

import android.content.ComponentName
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.pumping.*
import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.domain.*
import java.time.LocalDate

/*
 * The former Profile tab (ProfileScreen) was retired in followup 17 CP3: every function it offered is in Settings
 * (inventory: docs/gui/SETTINGS_MIGRATION.md §2; Settings → Profile holds the journey). This file keeps the existing
 * Settings sheets' shared editor (pumping reminders and pump parts, pending the reminder redesign). Privacy & About is
 * the read-only [AboutPage] since followup 17 CP6.
 */

@Composable
fun SettingsDetail(
    vm: PumpViewModel,
    s: Settings,
    page: String,
    notification: () -> Unit,
    close: () -> Unit,
) {
    var interval by rememberSaveable { mutableStateOf(s.reminderMinutes.toString()) }
    var reference by rememberSaveable { mutableStateOf(s.pumpReference.name) }
    var morning by rememberSaveable { mutableStateOf(s.morningHour.toString()) }
    var parts by rememberSaveable { mutableStateOf(s.partsDays.toString()) }
    val title =
        when (page) {
            "reminderSettings" -> "Reminder Settings"
            "parts" -> "Pump Parts Reminder"
            else -> "Settings"
        }
    EditorLayout(
        title,
        close,
        {
            vm.launch {
                fun positive(text: String, max: Int): Int {
                    val n = text.toIntOrNull() ?: error("Enter a whole number")
                    require(n in 1..max) { "Value must be between 1 and $max" }
                    return n
                }
                when (page) {
                    "reminderSettings" -> {
                        val mins = positive(interval, 10080)
                        val hour = morning.toIntOrNull() ?: error("Enter an hour")
                        require(hour in 0..23) { "Hour must be 0–23" }
                        vm.app.reminders.changeOptions(
                            vm.app,
                            mins,
                            PumpReference.from(reference),
                            hour,
                        )
                    }
                    "parts" -> {
                        val d = positive(parts, 3650)
                        vm.store.int("partsDays", d)
                        vm.store.long("partsAt", System.currentTimeMillis() + d * 86400000L)
                        notification()
                        vm.app.reminders.schedule(
                            "parts",
                            System.currentTimeMillis() + d * 86400000L,
                        )
                    }
                }
                close()
            }
        },
    ) {
        when (page) {
            "reminderSettings" -> {
                Field("Default interval (minutes)", interval, { interval = it }, true)
                Field("Morning resume hour (0–23)", morning, { morning = it }, true)
                Text("Measure time between pumps from:")
                Choices(
                    PumpReference.entries.map { it.label },
                    PumpReference.from(reference).label,
                ) { label ->
                    reference = PumpReference.entries.first { it.label == label }.name
                }
                Text(
                    "Start is the default. Saving a changed reference or interval recalculates enabled automatic reminders. Session timestamps stay unchanged."
                )
                ReminderDeliverySettings(vm, notification)
                val alarm by vm.store.pumpAlarm.collectAsState(initial = PumpAlarmState())
                Toggle(
                    "Pump reminders",
                    alarm.enabled,
                    { enabled ->
                        if (enabled) notification()
                        vm.launch {
                            if (enabled) vm.app.reminders.enableAutomatic(vm.app)
                            else vm.reminder(0)
                        }
                    },
                )
                if (alarm.enabled && alarm.due == 0L) Text("Waiting for a pump with valid timing.")
            }
            "parts" -> {
                Field("Remind me in (days)", parts, { parts = it }, true)
                Text(
                    "Choose your own interval based on your pump manufacturer’s instructions. Save schedules a one-time reminder."
                )
                if (s.partsAt > 0) {
                    Text("Scheduled: ${dateTime(s.partsAt,s)}")
                    TextButton({
                        vm.launch {
                            vm.store.long("partsAt", 0)
                            vm.app.reminders.schedule("parts", 0)
                            close()
                        }
                    }) {
                        Text("Cancel parts reminder")
                    }
                }
            }
            else -> Text("Unknown settings page.")
        }
    }
}

package app.pumping

import android.app.Application
import android.os.SystemClock
import android.provider.Settings.Global
import androidx.lifecycle.*
import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.observability.Observation
import app.pumping.observability.ResultCode
import app.pumping.ui.ImportFlow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PumpViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as PumpingApp
    val repo = app.repository
    val syncConflicts=repo.db.syncDao().conflicts().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val store = app.settings
    val feedings = repo.feeding.feedings().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val formulas = repo.feeding.formulas().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val feedingWithdrawals = repo.feeding.withdrawals().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val openFeeding = MutableStateFlow(false)
    val feedingAlarm = store.feedingAlarm.stateIn(viewModelScope,SharingStarted.Eagerly,FeedingAlarmState())
    val sessions =
        repo.dao
            .sessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val detailedSessionIds = repo.dao.detailedSessionIds().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val phases = repo.dao.sessionPhases().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pumps = repo.dao.pumpProfiles().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val bags =
        repo.dao
            .balances()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val movements =
        repo.dao
            .movements()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val timer = store.timer.stateIn(viewModelScope, SharingStarted.Eagerly, TimerState())
    val error = MutableStateFlow<String?>(null)
    /** The open backup file. Held here so that rotating the screen, or choosing where a safety copy goes, keeps it. */
    val importFlow = ImportFlow(repo, store, viewModelScope, imported = { this.app.reminders.restore(this.app) }, report = { ok ->
        this.app.observability.diagnostic(if (ok) Observation.BACKUP_IMPORT else Observation.BACKUP_ERROR,
            if (ok) ResultCode.SUCCESS else ResultCode.INVALID, critical = !ok)
    })
    private val mutex = Mutex()
    val boot
        get() = Global.getInt(app.contentResolver, Global.BOOT_COUNT, 0)

    init {
        launch { repo.sync.audit() }
        launch { combine(store.settings,repo.feeding.feedings()) { s,rows ->
            listOf(s.feedingMinutes,s.feedingReference,s.feedingAutomatic,rows.map { Triple(it.id,it.start,it.end) })
        }.distinctUntilChanged().collect { app.feedingReminders.restore(app) } }
        launch {
            val t = store.timer.first()
            if (t.id.isNotEmpty() && repo.dao.session(t.id) != null)
                store.saveTimer(TimerState(targetMinutes = t.targetMinutes))
            combine(store.settings, repo.dao.sessions(), repo.dao.balances(), store.timer) {
                    s,
                    sessions,
                    bags,
                    timer ->
                    // Observe data edits while alive; delivery itself is owned by AlarmManager.
                    listOf(
                        s.nextPump,
                        s.reminderMinutes,
                        s.pumpReference,
                        s.partsAt,
                        s.expiryAlerts,
                        s.lastExpiryAlert,
                        sessions.map { Triple(it.id, it.start, it.end) },
                        bags.map { Triple(it.bag.id, it.bag.expires, it.remaining) },
                        timer,
                    )
                }
                .distinctUntilChanged()
                .collect { app.reminders.restore(app) }
        }
    }

    fun launch(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                app.observability.diagnostic(Observation.ACTION_ERROR, ResultCode.FAILURE, critical = true)
                error.value = e.message ?: "Action could not be completed"
            }
        }
    }

    suspend fun timerAction(action: String, target: Int? = null) =
        mutex.withLock {
            val t = store.timer.first()
            val now = System.currentTimeMillis()
            val tick = SystemClock.elapsedRealtime()
            val elapsed = t.elapsed(tick, boot)
            val next =
                when (action) {
                    "target" -> t.copy(targetMinutes = target ?: 15)
                    "reset" -> TimerState(targetMinutes = t.targetMinutes)
                    "pause" -> t.copy(accumulated = elapsed, running = false, tick = 0)
                    "done" ->
                        t.copy(accumulated = elapsed, running = false, tick = 0, draftEnd = now)
                    else ->
                        if (t.id.isEmpty())
                            TimerState(newId(), now, 0, tick, boot, true, t.targetMinutes)
                        else t.copy(running = true, tick = tick, boot = boot, draftEnd = 0)
                }
            store.saveTimer(next)
            app.reminders.schedule(
                "timer",
                if (next.running)
                    now + maxOf(1000, next.targetMinutes * 60000L - next.elapsed(tick, boot))
                else 0,
            )
        }

    suspend fun save(s: Session, allocations: List<Allocation>, remindAt: Long?, phases: List<SessionPhase>? = null) {
        repo.saveSession(s, allocations, phases)
        if (store.timer.first().id == s.id) {
            store.saveTimer(TimerState(targetMinutes = store.timer.first().targetMinutes))
            app.reminders.schedule("timer", 0)
        }
        if (remindAt != null) reminder(remindAt) else app.reminders.restore(app)
    }

    suspend fun reminder(time: Long) {
        app.reminders.setPumpReminder(app, time)
    }
}

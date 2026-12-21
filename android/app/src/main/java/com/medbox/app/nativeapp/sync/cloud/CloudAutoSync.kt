package com.medbox.app.nativeapp.sync.cloud

import android.app.job.JobScheduler
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.room.InvalidationTracker
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine as Schedule
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** Room is the durable outbox. Only a successful push advances its per-document fingerprint. */
object CloudAutoSync {
    private const val JOB_ID = 0x4d4243
    private val current = MutableStateFlow<String?>(null)
    val status = current.asStateFlow()
    private val familySignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal val familyUpdates = familySignal.asSharedFlow()

    private fun online(context: Context) = callbackFlow {
        val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        fun update() {
            val active = manager.activeNetwork
            trySend(active != null && manager.getNetworkCapabilities(active)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update()
            override fun onLost(network: Network) = update()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
        }
        manager.registerDefaultNetworkCallback(callback)
        update()
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun schedule(context: Context, enabled: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return
        if (!enabled) jobs.cancel(JOB_ID)
        else if (jobs.getPendingJob(JOB_ID) == null) {
            jobs.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, CloudSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60_000L)
                .build())
        }
    }

    suspend fun run(context: Context, app: NativeAppContainer) = withContext(Dispatchers.IO) {
        val client = app.cloudSyncClient
        client.authChanges.collectLatest {
            val session = client.getStoredSession()
            runCatching { schedule(context, session != null) }
            current.value = null
            if (session == null) return@collectLatest
            if (session.id != app.preferencesStore.snapshot().cloudOwnerId) {
                current.value = "请重新登录原账号"
                return@collectLatest
            }
            online(context).catch { emit(true) }.collectLatest { connected ->
                if (connected) observe(app, session)
                else current.value = "离线待同步"
            }
        }
    }

    private suspend fun observe(app: NativeAppContainer, session: CloudSession) = coroutineScope {
        val events = Channel<Unit>(Channel.CONFLATED)
        val tracker = app.database.invalidationTracker
        val observer = object : InvalidationTracker.Observer(
            "medications", "reminder_rules", "schedule_revisions", "intake_logs",
            "inventory_operations", "reminder_periods", "photos"
        ) {
            override fun onInvalidated(tables: Set<String>) { events.trySend(Unit) }
        }
        tracker.addObserver(observer)
        try {
            launch {
                app.preferencesStore.preferencesFlow.map { it.userProfileName to it.userAvatarId }
                    .distinctUntilChanged().collect { events.trySend(Unit) }
            }
            launch {
                var retry = 3_000L
                while (isActive) {
                    val closed = CompletableDeferred<Unit>()
                    val socket = app.cloudSyncClient.live(session, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            retry = 3_000L
                            events.trySend(Unit)
                        }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (text == "sync") events.trySend(Unit)
                            if (text == "family") familySignal.tryEmit(Unit)
                        }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            closed.complete(Unit)
                        }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            closed.complete(Unit)
                        }
                    })
                    try { closed.await() } finally { socket.cancel() }
                    delay(retry)
                    retry = (retry * 2).coerceAtMost(180_000L)
                    events.trySend(Unit)
                }
            }
            var backoff = 3_000L
            for (event in events) {
                current.value = "待同步"
                delay(550)
                events.tryReceive()
                current.value = "同步中"
                try {
                    app.cloudSyncCoordinator.synchronize()
                    current.value = "已同步"
                    backoff = 3_000L
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    current.value = failureLabel(e)
                    if (e is CloudApiException && e.httpCode == 401) {
                        coroutineContext.cancelChildren()
                        break
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(180_000L)
                    events.trySend(Unit)
                }
            }
        } finally {
            tracker.removeObserver(observer)
            events.close()
        }
    }

    internal fun failureLabel(error: Exception): String = when ((error as? CloudApiException)?.httpCode) {
        401 -> "请重新登录"
        422 -> "部分照片无法同步"
        409 -> if (error.message?.contains("空间不足") == true) "云端空间不足" else "同步冲突"
        else -> "同步失败，稍后重试"
    }
}

/** Connected periodic catch-up while Android permits background work. */
class CloudSyncJob : JobService() {
    private var job: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        job = CoroutineScope(Dispatchers.IO).launch {
            val app = NativeAppContainer.getInstance(applicationContext)
            val retry = try {
                if (app.cloudSyncClient.getStoredSession() != null) app.cloudSyncCoordinator.synchronize()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e !is CloudApiException || e.httpCode !in setOf(401, 409)
            }
            withContext(Dispatchers.Main) { jobFinished(params, retry) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}

internal fun notificationIds(day: String, slot: String, extraTimes: List<String>): Set<Int> = buildSet {
    val base = ReminderPlanBuilder.groupTag(day, slot)
    for (tag in listOf(base) + extraTimes.map { "$base@${it.replace(":", "")}" }) {
        add(ReminderPlanBuilder.stableNotificationId("$tag:dose"))
        for (index in 1..ReminderPlanBuilder.MAX_REPEATS_PER_GROUP) {
            add(ReminderPlanBuilder.stableNotificationId("$tag:repeat-$index"))
        }
        add(kotlin.math.abs("$tag:snooze".hashCode()) or 1)
    }
}

internal suspend fun cancelCompletedNotifications(
    context: Context, db: MedboxDatabase, finished: List<IntakeLogEntity>, now: Long
) {
    val day = Schedule.toLocalDate(now)
    val slots = finished.filter { Schedule.toLocalDate(it.dueAt) == day }.map { it.slot }.toSet()
    if (slots.isEmpty()) return
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val active = manager.activeNotifications.map { it.id }.toSet()
    if (active.isEmpty()) return
    val meds = db.medicationDao().listActive()
    val byId = meds.associateBy { it.id }
    val revisions = Schedule.resolveEffectiveRevisions(
        meds, db.reminderRuleDao().listActive(), db.scheduleRevisionDao().listAll(), day
    )
    val periods = db.reminderPeriodDao().listAll().associateBy { it.slot }
    val bounds = Schedule.localDayBounds(day)
    val logs = db.intakeLogDao().listByDueRange(bounds.first, bounds.second)
    val pending = Schedule.generateOccurrences(revisions, day, day).filter { occ ->
        val med = byId[occ.medId] ?: return@filter false
        val expiry = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)?.expiryLocalDate ?: med.expiryLocalDate
        !InventoryUnitRules.isExpiredOn(expiry, day) && Schedule.findLogForOccurrence(occ, logs) == null
    }.map { it.slot }.toSet()
    for (slot in slots - pending) {
        val extras = ReminderPlanBuilder.parseExtraTimes(periods[slot]?.extraTimesJson)
        notificationIds(day, slot, extras).intersect(active).forEach { manager.cancel(it) }
    }
}

package website.sung.mangossh.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import website.sung.mangossh.MainActivity
import website.sung.mangossh.MangoSshApplication
import website.sung.mangossh.R
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent

/**
 * Foreground owner for every live user-initiated terminal session.
 *
 * The service observes the application-scoped controller rather than an
 * Activity. It therefore keeps sessions alive after the task UI leaves the
 * screen and provides one notification shortcut per session for restoration.
 */
class SessionForegroundService : Service() {
    /**
     * The collector below runs on the main thread, so anything escaping it would
     * reach Android's default uncaught handler and close the app. Notification
     * and foreground-service calls are exactly the kind that Android can refuse
     * depending on process state, so they are reported instead.
     */
    private val coroutineFailureHandler = CoroutineExceptionHandler { _, error ->
        MangoLog.warn(MangoLogEvent.SESSION_COROUTINE_FAILED, error)
    }
    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineFailureHandler)
    private val sessionNotificationIds = mutableMapOf<String, Int>()
    private val nextNotificationId = AtomicInteger(FIRST_SESSION_NOTIFICATION_ID)
    private var foregroundStarted = false
    private val sessionWakeLock by lazy { createSessionWakeLock(this) }

    /**
     * Set once this instance has decided it owns no work.
     *
     * `stopSelf()` does not destroy the service synchronously and does not drop
     * an already queued start intent, so `onStartCommand` can still arrive
     * afterwards. Promoting to the foreground again at that point asks Android
     * for an exemption this instance has already released, which it may refuse
     * outright.
     */
    private var stopping = false

    /** Start id of the most recent [onStartCommand]; [NO_START_ID] until one arrives. */
    private var latestStartId = NO_START_ID

    private val runtime
        get() = (application as MangoSshApplication).sessionRuntime
    private val sessionController
        get() = runtime.sessionController
    private val embeddedTsnetManager
        get() = runtime.embeddedTsnetManager
    private val appForegroundState
        get() = (application as MangoSshApplication).appForegroundState

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        // StateFlow emits its current value as soon as collection begins. A
        // failed connection can therefore leave the controller empty before
        // this service reaches onStartCommand. Enter the foreground first so
        // every startForegroundService call satisfies Android's contract even
        // when the service immediately discovers that there is nothing to own.
        if (ensureForeground()) {
            MangoLog.info(MangoLogEvent.FOREGROUND_SERVICE_STARTED)
        }
        // A bounded lease avoids a permanent battery drain if this renewal
        // stops. Run on the same dispatcher as work snapshots and teardown so
        // a stale renewal cannot reacquire after the final session closes.
        serviceScope.launch {
            while (isActive) {
                delay(SessionWakeLock.RENEW_INTERVAL_MILLIS)
                sessionWakeLock.renew()
            }
        }
        serviceScope.launch {
            combine(
                sessionController.sessions,
                embeddedTsnetManager.foregroundRequired,
                appForegroundState.foreground,
                sessionController.hasActiveTransfers,
                sessionController.forwardingWork,
            ) { sessions, tsnetRequired, uiForeground, activeTransfers, forwards ->
                WorkSnapshot(sessions, tsnetRequired, uiForeground, activeTransfers, forwards)
            }.collect { work ->
                renderWork(work.sessions, work.tsnetRequired, work.uiForeground, work.activeTransfers, work.forwards)
            }
        }
        val appLockStore = website.sung.mangossh.security.AppLockStore(applicationContext)
        serviceScope.launch {
            combine(
                sessionController.forwardAuthorization,
                sessionController.portForwards,
                runtime.accessState.locked,
                appForegroundState.foreground,
            ) { requests, forwards, locked, uiForeground ->
                if (uiForeground) return@combine false
                val reauthDisabled = appLockStore.configuration().reauthentication ==
                    website.sung.mangossh.security.ReauthenticationMode.DISABLED
                val profiles = runtime.vault.snapshot.value.profiles
                var needsUi = locked && forwards.any { it.phase == PortForwardRuntimePhase.WAITING_FOR_OPERATION }
                requests.forEach { request ->
                    val profile = profiles.firstOrNull { it.id == request.profileId }
                    val canAutoApprove = !locked && profile != null && (
                        profile.requireReauthentication == false ||
                            (profile.requireReauthentication == null && reauthDisabled)
                        )
                    if (canAutoApprove) {
                        sessionController.respondToForwardAuthorization(request.id, true)
                    } else {
                        needsUi = true
                    }
                }
                needsUi
            }.collect { notify ->
                renderForwardAuthNotification(notify)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // A fresh start request is a fresh foreground grant, so an instance that
        // had already decided to stop may own work again.
        stopping = false
        ensureForeground()
        renderWork(
            sessions = sessionController.sessions.value,
            tsnetRequired = embeddedTsnetManager.foregroundRequired.value,
            uiForeground = appForegroundState.foreground.value,
            activeTransfers = sessionController.hasActiveTransfers.value,
            forwards = sessionController.forwardingWork.value,
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        sessionWakeLock.close()
        clearSessionNotifications()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
            isForegroundActive = false
        }
        MangoLog.info(MangoLogEvent.FOREGROUND_SERVICE_STOPPED)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun renderWork(
        sessions: List<TerminalSessionState>,
        tsnetRequired: Boolean,
        uiForeground: Boolean,
        activeTransfers: Boolean,
        forwards: ForwardingWork,
    ) {
        val pendingForwards = forwards.pending || sessionController.hasForwardIntents
        if (sessions.isEmpty() && !tsnetRequired && !pendingForwards) {
            // Defer stopping until onStartCommand delivers a valid startId so onCreate() does not race the initial start request.
            if (latestStartId == NO_START_ID) return
            sessionWakeLock.close()
            stopping = true
            clearSessionNotifications()
            if (foregroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                isForegroundActive = false
            }
            stopWhenIdle()
            return
        }

        if (!ensureForeground()) return
        sessionWakeLock.update(
            hasSessions = sessions.isNotEmpty() || pendingForwards,
            foregroundOwned = foregroundStarted,
            uiForeground = uiForeground,
            activeTransfers = activeTransfers,
            activeForwards = forwards.awake,
        )

        // Posting notifications is a best-effort presentation concern: the
        // sessions themselves stay alive either way, so a rejected post must not
        // end the process this service exists to keep running.
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(
                SUMMARY_NOTIFICATION_ID,
                buildSummaryNotification(tsnetOnly = sessions.isEmpty() && tsnetRequired),
            )
            val liveIds = sessions.mapTo(mutableSetOf()) { it.id }
            sessions.forEach { session ->
                manager.notify(notificationIdFor(session.id), buildSessionNotification(session))
            }
            sessionNotificationIds
                .filterKeys { it !in liveIds }
                .toMap()
                .forEach { (sessionId, notificationId) ->
                    manager.cancel(notificationId)
                    sessionNotificationIds.remove(sessionId)
                }
        }.onFailure { error -> MangoLog.warn(MangoLogEvent.SESSION_TEARDOWN_FAILED, error) }
    }

    /**
     * Synchronously acknowledges a foreground-service launch before observing
     * mutable session state. Fast DNS or socket failures may remove the final
     * session before Android dispatches [onStartCommand], but they must never
     * leave a startForegroundService request unacknowledged.
     *
     * Android refuses the promotion outright when the process is not in an
     * allowed state, and this runs on the main thread, so the refusal is
     * reported and the service gives up its work rather than closing the app.
     *
     * Returns whether the service currently holds foreground ownership.
     */
    private fun ensureForeground(): Boolean {
        if (stopping) return false
        if (foregroundStarted) return true
        try {
            ServiceCompat.startForeground(
                this,
                SUMMARY_NOTIFICATION_ID,
                buildSummaryNotification(tsnetOnly = false),
                foregroundServiceType(),
            )
        } catch (error: RuntimeException) {
            MangoLog.warn(MangoLogEvent.FOREGROUND_SERVICE_START_DENIED, error)
            sessionWakeLock.close()
            stopping = true
            // A launch request can succeed before Android later rejects the
            // actual promotion here. No connection or embedded network runtime
            // may survive without the foreground owner it was promised.
            sessionController.onForegroundServiceUnavailable(error)
            embeddedTsnetManager.onForegroundServiceUnavailable()
            stopWhenIdle()
            return false
        }
        foregroundStarted = true
        isForegroundActive = true
        return true
    }

    /**
     * Stops this instance without discarding a start request queued behind the
     * one it just handled.
     *
     * Stopping by start id is what preserves that, but Android only issues start
     * ids from [onStartCommand]; the observer in [onCreate] can decide there is
     * no work before the first one arrives, and `stopSelf(0)` would never match.
     */
    private fun stopWhenIdle() {
        if (latestStartId == NO_START_ID) stopSelf() else stopSelf(latestStartId)
    }

    private fun renderForwardAuthNotification(visible: Boolean) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            if (visible) {
                manager.notify(FORWARD_AUTH_NOTIFICATION_ID, buildForwardAuthNotification())
            } else {
                manager.cancel(FORWARD_AUTH_NOTIFICATION_ID)
            }
        }.onFailure { error -> MangoLog.warn(MangoLogEvent.SESSION_TEARDOWN_FAILED, error) }
    }

    private fun buildForwardAuthNotification(): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(appString(R.string.port_forward_auth_notification_title))
        .setContentText(appString(R.string.port_forward_auth_notification_text))
        .setContentIntent(summaryPendingIntent())
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(buildPublicNotification())
        .build()

    private fun buildSummaryNotification(tsnetOnly: Boolean): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_mangossh)
        .setContentTitle(appString(R.string.active_sessions_notification_title))
        .setContentText(
            appString(
                if (tsnetOnly) {
                    R.string.embedded_tsnet_notification_text
                } else {
                    R.string.active_sessions_notification_text
                },
            ),
        )
        .setContentIntent(summaryPendingIntent())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setGroup(GROUP_KEY)
        .setGroupSummary(true)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(buildPublicNotification())
        .build()

    private fun buildSessionNotification(session: TerminalSessionState): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mangossh)
            .setContentTitle(appString(R.string.active_session_notification_title, session.title))
            .setContentText(phaseText(session.phase))
            .setContentIntent(sessionPendingIntent(session.id))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setGroup(GROUP_KEY)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(buildPublicNotification())
            .build()

    /** Produces a lock-screen-safe version that never includes profile or endpoint data. */
    private fun buildPublicNotification(): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_mangossh)
        .setContentTitle(appString(R.string.active_sessions_notification_public_title))
        .setContentText(appString(R.string.active_sessions_notification_public_text))
        .setContentIntent(summaryPendingIntent())
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()

    private fun phaseText(phase: TerminalSessionPhase): String = when (phase) {
        TerminalSessionPhase.CONNECTING -> appString(R.string.active_session_notification_connecting)
        TerminalSessionPhase.VERIFYING_HOST_KEY -> appString(R.string.active_session_notification_verifying)
        TerminalSessionPhase.AUTHENTICATING -> appString(R.string.active_session_notification_authenticating)
        TerminalSessionPhase.OPEN -> appString(R.string.active_session_notification_open)
        TerminalSessionPhase.FAILED,
        TerminalSessionPhase.CLOSED -> appString(R.string.active_sessions_notification_text)
    }

    private fun summaryPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
        intent.setPackage(packageName)
        intent.action = MainActivity.ACTION_OPEN_SESSIONS
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(this, SUMMARY_PENDING_INTENT_REQUEST_CODE, intent, pendingIntentFlags())
    }

    private fun sessionPendingIntent(sessionId: String): PendingIntent {
        val intent = MainActivity.sessionIntent(this, sessionId)
        return PendingIntent.getActivity(this, notificationIdFor(sessionId), intent, pendingIntentFlags())
    }

    private fun pendingIntentFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun notificationIdFor(sessionId: String): Int =
        sessionNotificationIds.getOrPut(sessionId) { nextNotificationId.getAndIncrement() }

    private fun clearSessionNotifications() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(FORWARD_AUTH_NOTIFICATION_ID)
        sessionNotificationIds.values.forEach { notificationId -> manager.cancel(notificationId) }
        sessionNotificationIds.clear()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                appString(R.string.active_sessions_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = appString(R.string.active_sessions_channel_description)
                setShowBadge(false)
            },
        )
    }

    private fun foregroundServiceType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    } else {
        0
    }

    /** Everything [renderWork] needs, captured together so one change re-renders once. */
    private data class WorkSnapshot(
        val sessions: List<TerminalSessionState>,
        val tsnetRequired: Boolean,
        val uiForeground: Boolean,
        val activeTransfers: Boolean,
        val forwards: ForwardingWork,
    )

    companion object {
        private const val CHANNEL_ID = "active_ssh_sessions"
        private const val GROUP_KEY = "website.sung.mangossh.active_sessions"
        private const val SUMMARY_NOTIFICATION_ID = 4101
        private const val FORWARD_AUTH_NOTIFICATION_ID = 4102
        private const val FIRST_SESSION_NOTIFICATION_ID = 4200
        private const val SUMMARY_PENDING_INTENT_REQUEST_CODE = 4101

        /** Android never issues this as a start id, so it marks "no start command yet". */
        private const val NO_START_ID = 0

        /** Tracks whether an active foreground instance already owns process lifetime. */
        @Volatile
        internal var isForegroundActive: Boolean = false
            private set

        /** Starts service ownership only after the user begins a connection. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, SessionForegroundService::class.java),
            )
        }

    }
}

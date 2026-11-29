package com.github.muellerma.coffee

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.github.muellerma.coffee.appfunctions.ScreenAwakeState
import com.github.muellerma.coffee.tiles.CoffeeTile

/** Keeps the display awake until stopped manually, by timeout, or by locking the display. */
class ForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenOffReceiverRegistered = false

    private val stopAtDeadline = Runnable { stopSession() }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stopSession()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(
            NOTIFICATION_ID,
            createNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OR_UPDATE -> {
                if (intent.hasExtra(EXTRA_DURATION_MINUTES)) {
                    sessionDurationMinutes = intent.getIntExtra(EXTRA_DURATION_MINUTES, 0)
                }
                if (intent.hasExtra(EXTRA_ALLOW_DIMMING)) {
                    sessionAllowsDimming = intent.getBooleanExtra(EXTRA_ALLOW_DIMMING, true)
                }
                if (isRunning) {
                    acquireWakeLock()
                    restartTimer()
                } else {
                    startSession()
                }
            }
            ACTION_STOP -> stopSession()
            ACTION_TOGGLE -> if (isRunning) stopSession() else startSession()
            ACTION_NEXT_TIMEOUT -> {
                sessionDurationMinutes = null
                CoffeeSettings.selectNextTimeout(this, startAtFiveMinutes = !isRunning)
                if (isRunning) restartTimer() else startSession()
            }
            ACTION_RESTART_TIMEOUT -> if (isRunning) restartTimer() else startSession()
            ACTION_TOGGLE_DIMMING -> {
                sessionAllowsDimming = null
                CoffeeSettings.toggleDimming(this)
                if (isRunning) {
                    acquireWakeLock()
                    updateNotification()
                    CoffeeTile.updateListeningTiles()
                } else {
                    stopSession()
                }
            }
            else -> startSession()
        }
        return START_NOT_STICKY
    }

    private fun startSession() {
        if (isRunning) return

        acquireWakeLock()
        registerReceiver(
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            RECEIVER_NOT_EXPORTED
        )
        screenOffReceiverRegistered = true
        isRunning = true
        restartTimer()
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        releaseWakeLock()
        val level = if (currentAllowsDimming(this)) {
            PowerManager.SCREEN_DIM_WAKE_LOCK
        } else {
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(level, "$packageName:keep-screen-on")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun restartTimer() {
        handler.removeCallbacks(stopAtDeadline)

        startedAt = SystemClock.elapsedRealtime()
        val timeout = currentDurationMinutes(this)
        deadline = timeout.takeIf { it > 0 }
            ?.let { startedAt + it * 60_000L }
        deadline?.let {
            handler.postDelayed(stopAtDeadline, (it - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
        updateNotification()
        CoffeeTile.updateListeningTiles()
    }

    private fun stopSession() {
        isRunning = false
        sessionDurationMinutes = null
        sessionAllowsDimming = null
        handler.removeCallbacksAndMessages(null)
        deadline = null
        startedAt = 0L
        releaseWakeLock()
        unregisterScreenOffReceiver()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        CoffeeTile.updateListeningTiles()
    }

    private fun releaseWakeLock() {
        val lock = wakeLock
        wakeLock = null
        if (lock?.isHeld == true) lock.release()
    }

    override fun onDestroy() {
        isRunning = false
        sessionDurationMinutes = null
        sessionAllowsDimming = null
        handler.removeCallbacksAndMessages(null)
        deadline = null
        startedAt = 0L
        releaseWakeLock()
        unregisterScreenOffReceiver()
        CoffeeTile.updateListeningTiles()
        super.onDestroy()
    }

    private fun unregisterScreenOffReceiver() {
        if (screenOffReceiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            screenOffReceiverRegistered = false
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).apply {
            deleteNotificationChannel(LEGACY_NOTIFICATION_CHANNEL_ID)
            createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    getString(R.string.app_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.notification_channel_description)
                    setShowBadge(false)
                    enableVibration(false)
                    enableLights(false)
                    setSound(null, null)
                }
            )
        }
    }

    private fun updateNotification() {
        if (isRunning) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification())
        }
    }

    private fun createNotification(): Notification {
        val accentColor = getColor(R.color.coffee_accent)
        val allowsDimming = currentAllowsDimming(this)
        val currentDeadline = deadline
        val timeMetric = if (currentDeadline != null) {
            Notification.Metric(
                Notification.Metric.TimeDifference.forTimer(
                    currentDeadline,
                    Notification.Metric.TimeDifference.FORMAT_CHRONOMETER
                ),
                getString(R.string.metric_remaining)
            )
        } else {
            val baseElapsed = startedAt.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
            Notification.Metric(
                Notification.Metric.TimeDifference.forStopwatch(
                    baseElapsed,
                    Notification.Metric.TimeDifference.FORMAT_CHRONOMETER
                ),
                getString(R.string.metric_awake)
            )
        }
        val displayMetric = Notification.Metric(
            Notification.Metric.FixedText(
                getString(if (allowsDimming) R.string.metric_mode_dim else R.string.metric_mode_bright)
            ),
            getString(R.string.metric_display)
        )
        val metricStyle = Notification.MetricStyle()
            .addMetric(timeMetric)
            .addMetric(displayMetric)
            .setCriticalMetric(0)

        return Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coffee_symbol)
            .setContentTitle(getString(R.string.notification_title))
            .setSubText(getString(R.string.tap_to_turn_off))
            .setContentIntent(serviceIntent(ACTION_STOP, 0))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(accentColor)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setRequestPromotedOngoing(true)
            .setStyle(metricStyle)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_schedule_rounded),
                    getString(R.string.action_next),
                    serviceIntent(ACTION_NEXT_TIMEOUT, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_refresh_rounded),
                    getString(R.string.action_restart),
                    serviceIntent(ACTION_RESTART_TIMEOUT, 2)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_brightness_rounded),
                    getString(
                        if (allowsDimming) R.string.action_bright else R.string.action_dim
                    ),
                    serviceIntent(ACTION_TOGGLE_DIMMING, 3)
                ).build()
            )
            .build()
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getForegroundService(
            this,
            requestCode,
            Intent(this, ForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    companion object {
        const val ACTION_START_OR_UPDATE = "com.github.muellerma.coffee.action.START_OR_UPDATE"
        const val EXTRA_DURATION_MINUTES = "extra_duration_minutes"
        const val EXTRA_ALLOW_DIMMING = "extra_allow_dimming"

        const val ACTION_TOGGLE = "com.github.muellerma.coffee.action.TOGGLE"
        private const val ACTION_STOP = "com.github.muellerma.coffee.action.STOP"
        const val ACTION_NEXT_TIMEOUT = "com.github.muellerma.coffee.action.NEXT_TIMEOUT"
        const val ACTION_RESTART_TIMEOUT = "com.github.muellerma.coffee.action.RESTART_TIMEOUT"
        const val ACTION_TOGGLE_DIMMING = "com.github.muellerma.coffee.action.TOGGLE_DIMMING"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_CHANNEL_ID = "screen_on_status_v3"
        private const val LEGACY_NOTIFICATION_CHANNEL_ID = "screen_on_status_v2"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var sessionDurationMinutes: Int? = null
            private set

        @Volatile
        var sessionAllowsDimming: Boolean? = null
            private set

        @Volatile
        var deadline: Long? = null
            private set

        @Volatile
        var startedAt: Long = 0L
            private set

        val remainingSeconds: Long?
            get() = if (isRunning) {
                deadline?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0) / 1000 }
            } else {
                null
            }

        fun currentAllowsDimming(context: Context): Boolean =
            sessionAllowsDimming ?: CoffeeSettings.allowsDimming(context)

        fun currentDurationMinutes(context: Context): Int =
            sessionDurationMinutes ?: CoffeeSettings.timeoutMinutes(context)

        fun currentState(context: Context): ScreenAwakeState {
            val mode = if (currentAllowsDimming(context)) "DIM" else "BRIGHT"
            return ScreenAwakeState(
                isAwake = isRunning,
                remainingSeconds = remainingSeconds,
                mode = mode
            )
        }

        fun startOrUpdate(
            context: Context,
            durationMinutes: Int?,
            allowDimming: Boolean?
        ): ScreenAwakeState {
            if (durationMinutes != null) {
                sessionDurationMinutes = durationMinutes
            }
            if (allowDimming != null) {
                sessionAllowsDimming = allowDimming
            }
            val intent = Intent(context, ForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                if (durationMinutes != null) putExtra(EXTRA_DURATION_MINUTES, durationMinutes)
                if (allowDimming != null) putExtra(EXTRA_ALLOW_DIMMING, allowDimming)
            }
            context.startForegroundService(intent)

            val targetDuration = durationMinutes ?: currentDurationMinutes(context)
            val calculatedRemaining = if (targetDuration > 0) targetDuration * 60L else null
            val mode = if (allowDimming ?: currentAllowsDimming(context)) "DIM" else "BRIGHT"
            return ScreenAwakeState(
                isAwake = true,
                remainingSeconds = calculatedRemaining,
                mode = mode
            )
        }

        fun stop(context: Context): ScreenAwakeState {
            val intent = Intent(context, ForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startForegroundService(intent)
            sessionDurationMinutes = null
            sessionAllowsDimming = null
            val mode = if (CoffeeSettings.allowsDimming(context)) "DIM" else "BRIGHT"
            return ScreenAwakeState(
                isAwake = false,
                remainingSeconds = null,
                mode = mode
            )
        }
    }
}

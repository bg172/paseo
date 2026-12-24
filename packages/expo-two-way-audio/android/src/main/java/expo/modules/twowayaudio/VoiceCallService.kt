package expo.modules.twowayaudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/** Keeps the process, its microphone and its audio alive while voice mode is on, like a phone call. */
class VoiceCallService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var overlay: VoiceCallOverlay? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HANG_UP, ACTION_TOGGLE_MUTE -> {
                // A button of a notification left over from an ended call must not keep the service alive.
                if (!active) stopSelf() else onAction?.invoke(intent.action!!)
                return START_NOT_STICKY
            }
        }
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            if (wakeLock == null) {
                // The screen may be off: the CPU has to stay up for capture and playback.
                wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "paseo:voice-call")
                    .apply { acquire() }
            }
            active = true
            current = this
            refreshOverlay()
        } catch (e: Exception) {
            Log.e("VoiceCallService", "Could not start the voice call service", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
    }

    override fun onDestroy() {
        active = false
        current = null
        overlay?.hide()
        overlay = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Voice mode", NotificationManager.IMPORTANCE_LOW),
            )
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setContentIntent(
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE),
            )
        }
        builder
            .setContentTitle("Voice mode is on")
            .setContentText(if (muted) "Microphone muted" else "Listening")
            .setSmallIcon(applicationInfo.icon)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        val mute = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now),
            if (muted) "Unmute" else "Mute",
            actionIntent(ACTION_TOGGLE_MUTE),
        ).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A call-style notification stays when the user swipes it, which Android 14 allows for other ongoing ones.
            val caller = Person.Builder().setName("Voice mode").setImportant(true).build()
            builder.setStyle(Notification.CallStyle.forOngoingCall(caller, actionIntent(ACTION_HANG_UP)))
        } else {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Hang up",
                    actionIntent(ACTION_HANG_UP),
                ).build(),
            )
        }
        return builder.addAction(mute).build()
    }

    private fun actionIntent(action: String): PendingIntent =
        PendingIntent.getService(
            this,
            0,
            Intent(this, VoiceCallService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun refreshOverlay() {
        if (appVisible) {
            overlay?.hide()
            return
        }
        val controls = overlay ?: VoiceCallOverlay(
            this,
            { onAction?.invoke(ACTION_TOGGLE_MUTE) },
            { onAction?.invoke(ACTION_HANG_UP) },
        ).also { overlay = it }
        controls.show(muted)
    }

    private fun refreshMuted() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        overlay?.setMuted(muted)
    }

    companion object {
        private const val CHANNEL_ID = "voice-call"
        private const val NOTIFICATION_ID = 4711
        const val ACTION_HANG_UP = "expo.modules.twowayaudio.HANG_UP"
        const val ACTION_TOGGLE_MUTE = "expo.modules.twowayaudio.TOGGLE_MUTE"
        private const val PREFERENCES = "paseo-voice-call"
        private const val EXPLAINED_OVERLAY = "explained-overlay"

        /** Set by the module: passes a button press on to JavaScript, which owns the voice session. */
        var onAction: ((String) -> Unit)? = null

        private var current: VoiceCallService? = null
        private var muted = false
        private var appVisible = true

        @Volatile
        var active = false
            private set

        fun start(context: Context) {
            // Set here as well: the activity can pause before onStartCommand has run.
            active = true
            muted = false
            val intent = Intent(context, VoiceCallService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun setMuted(value: Boolean) {
            Handler(Looper.getMainLooper()).post {
                if (muted == value) return@post
                muted = value
                current?.refreshMuted()
            }
        }

        fun setAppVisible(value: Boolean) {
            appVisible = value
            current?.refreshOverlay()
        }

        /**
         * Call once voice mode is on, so the microphone is allowed: Android 14 refuses a microphone service before
         * that.
         */
        fun confirm(context: Context) {
            if (current == null) start(context)
        }

        /** True once, if the floating controls are not allowed yet: the app then explains them and asks. */
        fun takeOverlayPrompt(context: Context): Boolean {
            if (VoiceCallOverlay.canShow(context)) return false
            val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            if (preferences.getBoolean(EXPLAINED_OVERLAY, false)) return false
            preferences.edit().putBoolean(EXPLAINED_OVERLAY, true).apply()
            return true
        }

        /** The system's "Display over other apps" page. */
        fun openOverlaySettings(context: Context) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e: Exception) {
                Log.w("VoiceCallService", "Could not open the overlay permission page", e)
            }
        }

        fun stop(context: Context) {
            active = false
            context.stopService(Intent(context, VoiceCallService::class.java))
        }
    }
}

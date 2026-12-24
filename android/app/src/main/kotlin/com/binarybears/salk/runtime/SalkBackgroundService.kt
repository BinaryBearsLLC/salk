package com.binarybears.salk.runtime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.binarybears.salk.MainActivity
import com.binarybears.salk.R

/** Pure interface bridging AppViewModel background reply delivery with Android notifications & service. */
interface BackgroundReplyNotifier {
    fun onBackgroundGenerationStarted()
    fun onBackgroundGenerationStopped()
    fun onBackgroundReplyDelivered(conversationTitle: String, replyPreview: String)
    fun clearDeliveredNotifications()
}

/**
 * Android notification helper & short foreground service coordinator for strictly local
 * background reply completion. Zero cloud push tokens, zero external services.
 */
class AndroidBackgroundReplyNotifier(
    private val context: Context,
) : BackgroundReplyNotifier {
    private val appContext = context.applicationContext

    init {
        ensureChannels(appContext)
    }

    override fun onBackgroundGenerationStarted() {
        runCatching {
            val intent = Intent(appContext, SalkBackgroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
        }.onFailure { error ->
            Log.w(TAG, "Unable to start background reply service: ${error.message}")
        }
    }

    override fun onBackgroundGenerationStopped() {
        runCatching {
            appContext.stopService(Intent(appContext, SalkBackgroundService::class.java))
        }
    }

    override fun onBackgroundReplyDelivered(conversationTitle: String, replyPreview: String) {
        onBackgroundGenerationStopped()
        if (!canPostNotifications(appContext)) return
        ensureChannels(appContext)

        val cleanTitle = conversationTitle.trim().take(60).ifEmpty { "Salk" }
        val cleanPreview = replyPreview
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(140)
            .ifEmpty { "Your on-device reply is ready." }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            REQUEST_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_REPLY_READY)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Reply ready · $cleanTitle")
            .setContentText(cleanPreview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanPreview))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pendingIntent)
            .build()

        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID_REPLY_READY, notification) }
    }

    override fun clearDeliveredNotifications() {
        onBackgroundGenerationStopped()
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIFICATION_ID_REPLY_READY) }
    }

    companion object {
        private const val TAG = "SalkBgReply"
        const val CHANNEL_PROGRESS = "salk_background_progress"
        const val CHANNEL_REPLY_READY = "salk_reply_ready"
        const val NOTIFICATION_ID_PROGRESS = 4101
        const val NOTIFICATION_ID_REPLY_READY = 4102
        private const val REQUEST_OPEN_APP = 4100

        fun canPostNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Background processing",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shown quietly while Salk finishes an on-device answer in the background."
                setShowBadge(false)
            }

            val readyChannel = NotificationChannel(
                CHANNEL_REPLY_READY,
                "Reply notifications",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Notifies you locally when Salk finishes answering while in the background."
            }

            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(readyChannel)
        }

        fun buildProgressNotification(context: Context): Notification {
            ensureChannels(context)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                REQUEST_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Salk is finishing your reply…")
                .setContentText("Running 100% locally on this phone")
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pendingIntent)
                .build()
        }
    }
}

/**
 * Android `shortService` foreground service keeping `:qvac_worker` alive briefly when the user
 * switches apps mid-reply so the answer completes and triggers a local notification.
 */
class SalkBackgroundService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = AndroidBackgroundReplyNotifier.buildProgressNotification(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    AndroidBackgroundReplyNotifier.NOTIFICATION_ID_PROGRESS,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            } else {
                startForeground(AndroidBackgroundReplyNotifier.NOTIFICATION_ID_PROGRESS, notification)
            }
        }.onFailure {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

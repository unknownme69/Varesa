package app.varesa

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Notifications for fresh discoveries.
 *
 * Notifications are optional and best-effort: on API 33+ the user must grant
 * the POST_NOTIFICATIONS permission before notifications are delivered. This
 * class never crashes when the permission is absent or the notification
 * service is unavailable.
 */
object VaresaNotifications {

    private const val CHANNEL_ID = "app.varesa.discoveries"
    private const val CHANNEL_NAME = "Fresh discoveries"
    private const val NOTIFICATION_ID = 1

    /** Creates the discovery notification channel (API 26+). Safe to call repeatedly. */
    @SuppressLint("NewApi")
    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        try {
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Newly discovered anime and artwork."
                        enableLights(true)
                        enableVibration(false)
                    }
                )
            }
        } catch (_: Exception) {
            // Notification channels are a best-effort feature.
        }
    }

    /**
     * Posts a fresh-discoveries notification. A no-op when notifications cannot
     * be delivered (permission not granted, service unavailable, etc.).
     */
    fun notifyFreshDiscoveries(context: Context, newItemCount: Int) {
        if (newItemCount <= 0) return
        ensureNotificationChannel(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
        }
        try {
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getResources().getQuantityString(
                    R.plurals.fresh_discoveries, newItemCount, newItemCount))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            // Best-effort: never fail the app because a notification could not post.
        }
    }
}

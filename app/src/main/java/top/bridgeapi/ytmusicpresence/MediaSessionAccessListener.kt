package top.bridgeapi.ytmusicpresence

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.util.Log

/** System-granted Notification Listener component required by MediaSessionManager. */
class MediaSessionAccessListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "Notification Listener connected; MediaSession access is available")
        notifySharingService(PresenceService.ACTION_ACCESS_GRANTED)
    }

    override fun onListenerDisconnected() {
        Log.w(TAG, "Notification Listener disconnected; checking whether access was revoked or the system temporarily unbound it")
        super.onListenerDisconnected()
        Handler(Looper.getMainLooper()).postDelayed({
            if (isEnabled(this)) {
                Log.i(TAG, "Notification Access remains enabled; requesting system rebind")
                runCatching { requestRebind(ComponentName(this, MediaSessionAccessListener::class.java)) }
                    .onFailure { Log.w(TAG, "Could not request Notification Listener rebind", it) }
                notifySharingService(PresenceService.ACTION_ACCESS_GRANTED)
            } else {
                notifySharingService(PresenceService.ACTION_ACCESS_REVOKED)
            }
        }, REBIND_CHECK_DELAY_MS)
    }

    private fun notifySharingService(action: String) {
        if (!getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE).getBoolean("enabled", false)) return
        runCatching {
            val serviceIntent = Intent(this, PresenceService::class.java).setAction(action)
            if (action == PresenceService.ACTION_ACCESS_GRANTED) {
                ContextCompat.startForegroundService(this, serviceIntent)
            } else {
                startService(serviceIntent)
            }
        }.onFailure { Log.w(TAG, "Could not notify the foreground monitor service", it) }
    }

    companion object {
        private const val TAG = "YTMusicPresence"
        private const val REBIND_CHECK_DELAY_MS = 750L

        fun isEnabled(context: Context): Boolean {
            val enabled = runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }.getOrDefault(false)
            if (enabled) return true
            // Some Android builds do not list the package until the listener is bound.
            val configured = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            return configured.split(':').any { entry ->
                runCatching { ComponentName.unflattenFromString(entry)?.packageName == context.packageName }
                    .getOrDefault(false)
            }
        }
    }
}

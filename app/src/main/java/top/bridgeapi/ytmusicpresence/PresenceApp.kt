package top.bridgeapi.ytmusicpresence

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class PresenceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE).edit()
            .putBoolean("enabled", false)
            .putBoolean("pendingAccessStart", false)
            .putString("status", "Not sharing")
            .putString("title", "")
            .putString("artist", "")
            .putString("album", "")
            .putString("track", "")
            .putString("playbackState", "")
            .putString("artworkPath", "")
            .apply()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(PresenceService.CHANNEL, "Music presence", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }
}

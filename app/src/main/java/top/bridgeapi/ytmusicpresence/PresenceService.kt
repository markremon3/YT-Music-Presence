package top.bridgeapi.ytmusicpresence

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

/** Monitors only YouTube Music's Android MediaSessions and mirrors their state to Discord. */
class PresenceService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val bridge by lazy { DiscordBridge() }
    private val stopped = AtomicBoolean(false)
    private val controllers = mutableMapOf<MediaSession.Token, ControllerRegistration>()
    private var selectedToken: MediaSession.Token? = null
    private var activeSnapshot: Playback? = null
    private var manager: MediaSessionManager? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var listenerRegistered = false
    private var sdkReady = false
    private var artworkRequest = 0L
    private lateinit var artworkCache: ArtworkCache

    private data class ControllerRegistration(
        val controller: MediaController,
        val callback: MediaController.Callback
    )

    private val callbackPump = object : Runnable {
        override fun run() {
            if (stopped.get()) return
            runCatching { bridge.nativePump() }
                .onFailure { Log.e(TAG, "Discord SDK callback pump failed", it) }
            // The Social SDK is callback-driven. This pumps SDK completions; it does not
            // poll playback or issue network requests.
            main.postDelayed(this, CALLBACK_PUMP_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        artworkCache = ArtworkCache(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSharing("Stopped by user")
                return START_NOT_STICKY
            }
            ACTION_ACCESS_REVOKED -> {
                stopSharing("Notification Access was revoked")
                return START_NOT_STICKY
            }
            ACTION_ACCESS_GRANTED -> {
                if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("enabled", false)) {
                    return START_NOT_STICKY
                }
            }
        }
        if (!hasNotificationAccess()) {
            Log.w(TAG, "Cannot start monitoring: Notification Access is not enabled")
            stopped.set(true)
            artworkCache.close()
            saveState("Notification Access is required", null, sharing = false)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        stopped.set(false)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
        startForeground(NOTIFICATION_ID, notification("Waiting for YouTube Music"))
        sdkReady = runCatching { bridge.nativeStart() }
            .onFailure { Log.e(TAG, "Discord Social SDK initialization failed", it) }
            .getOrDefault(false)
        Log.i(TAG, "Discord Social SDK initialized=$sdkReady")
        if (sdkReady) {
            // The service may have been process-killed while Discord retained its last
            // activity. Start from a known empty state before inspecting current sessions.
            runCatching { bridge.nativeClear() }
                .onFailure { Log.w(TAG, "Could not clear stale Discord activity on service start", it) }
        }
        main.removeCallbacks(callbackPump)
        main.post(callbackPump)
        registerMediaSessionMonitoring()
        if (listenerRegistered) refreshActiveSessions()
        return START_NOT_STICKY
    }

    private fun registerMediaSessionMonitoring() {
        if (listenerRegistered || stopped.get()) return
        try {
            val mediaSessionManager = getSystemService(MediaSessionManager::class.java)
            val listenerComponent = ComponentName(this, MediaSessionAccessListener::class.java)
            val listener = MediaSessionManager.OnActiveSessionsChangedListener { active ->
                main.post { if (!stopped.get()) updateControllers(active.orEmpty()) }
            }
            mediaSessionManager.addOnActiveSessionsChangedListener(listener, listenerComponent, main)
            manager = mediaSessionManager
            sessionsListener = listener
            listenerRegistered = true
            updateControllers(mediaSessionManager.getActiveSessions(listenerComponent))
            Log.i(TAG, "Registered MediaSessionManager active-session listener for YouTube Music")
        } catch (security: SecurityException) {
            Log.e(TAG, "MediaSession access denied; verify Notification Access", security)
            stopSharing("Notification Access is unavailable")
        } catch (error: Exception) {
            Log.e(TAG, "Could not register MediaSession listener", error)
            saveState("Could not monitor media sessions", null, sharing = true)
        }
    }

    private fun updateControllers(active: List<MediaController>) {
        if (stopped.get()) return
        val youtubeControllers = active.filter { it.packageName == YOUTUBE_MUSIC_PACKAGE }
        val tokens = youtubeControllers.mapTo(mutableSetOf()) { it.sessionToken }

        controllers.keys.toList().filterNot(tokens::contains).forEach { token ->
            controllers.remove(token)?.let { registration ->
                runCatching { registration.controller.unregisterCallback(registration.callback) }
            }
        }
        youtubeControllers.forEach { controller ->
            val token = controller.sessionToken
            if (!controllers.containsKey(token)) {
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        main.post { if (!stopped.get()) refreshSelectedController() }
                    }

                    override fun onExtrasChanged(extras: android.os.Bundle?) {
                        main.post { if (!stopped.get()) refreshSelectedController() }
                    }

                    override fun onQueueChanged(queue: List<MediaSession.QueueItem>?) {
                        main.post { if (!stopped.get()) refreshSelectedController() }
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        main.post { if (!stopped.get()) refreshSelectedController() }
                    }

                    override fun onSessionDestroyed() {
                        main.post { if (!stopped.get()) refreshActiveSessions() }
                    }
                }
                controllers[token] = ControllerRegistration(controller, callback)
                runCatching { controller.registerCallback(callback, main) }
                    .onFailure { Log.e(TAG, "Could not register YouTube Music controller callback", it) }
            }
        }

        val selected = chooseController(youtubeControllers)
        if (selected == null) {
            if (selectedToken != null || activeSnapshot != null) {
                Log.i(TAG, "No active YouTube Music MediaSession; clearing Discord activity")
                selectedToken = null
                activeSnapshot = null
                artworkRequest++
                clearDiscordActivity("YouTube Music MediaSession disappeared")
                persistArtworkPath(null)
            }
            saveState("Sharing — waiting for YouTube Music", null, sharing = true)
            return
        }

        selectedToken = selected.sessionToken
        publishController(selected)
    }

    private fun chooseController(candidates: List<MediaController>): MediaController? {
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { controller ->
            when (controller.playbackState?.state) {
                PlaybackState.STATE_PLAYING,
                PlaybackState.STATE_FAST_FORWARDING,
                PlaybackState.STATE_REWINDING -> 5
                PlaybackState.STATE_BUFFERING,
                PlaybackState.STATE_CONNECTING,
                PlaybackState.STATE_PAUSED -> 4
                PlaybackState.STATE_STOPPED -> 2
                PlaybackState.STATE_NONE,
                null -> 1
                else -> 3
            }
        }
    }

    private fun refreshSelectedController() {
        val token = selectedToken ?: return refreshActiveSessions()
        val current = controllers[token]?.controller
        if (current == null || current.packageName != YOUTUBE_MUSIC_PACKAGE) return refreshActiveSessions()
        // Re-evaluate in case YouTube Music created a newer session while a callback was queued.
        val candidates = controllers.values.map { it.controller }
        val selected = chooseController(candidates)
        if (selected == null) refreshActiveSessions() else {
            selectedToken = selected.sessionToken
            publishController(selected)
        }
    }

    private fun refreshActiveSessions() {
        if (stopped.get()) return
        val mediaSessionManager = manager ?: return
        try {
            val component = ComponentName(this, MediaSessionAccessListener::class.java)
            updateControllers(mediaSessionManager.getActiveSessions(component))
        } catch (error: SecurityException) {
            Log.e(TAG, "Notification Access was revoked while monitoring", error)
            stopSharing("Notification Access was revoked")
        }
    }

    private fun publishController(controller: MediaController) {
        if (controller.packageName != YOUTUBE_MUSIC_PACKAGE) return
        val raw = Playback.from(controller) ?: run {
            clearIfNoUsableState("YouTube Music has no readable playback state")
            return
        }
        val old = activeSnapshot
        val sameTrack = old != null && old.sessionToken == raw.sessionToken && old.trackKey == raw.trackKey
        val snapshot = raw.withMissingMetadataFrom(old?.takeIf { sameTrack })

        // Keep logs useful without recording the user's listening history.
        Log.i(TAG, "YouTube Music MediaSession: state=${snapshot.state} titlePresent=${snapshot.title.isNotBlank()} artistPresent=${snapshot.artist.isNotBlank()} albumPresent=${snapshot.album.isNotBlank()} positionMs=${snapshot.currentPositionMs()} durationMs=${snapshot.durationMs ?: -1}")
        when (snapshot.state) {
            Playback.State.NONE, Playback.State.STOPPED -> {
                clearIfNoUsableState("YouTube Music state=${snapshot.state}")
                return
            }
            Playback.State.PLAYING, Playback.State.PAUSED, Playback.State.BUFFERING -> Unit
        }
        val notPlaying = snapshot.state != Playback.State.PLAYING
        if (notPlaying) {
            val reason = if (snapshot.state == Playback.State.PAUSED) "playback paused" else "playback buffering"
            clearDiscordActivity(reason)
        }
        if (snapshot.title.isBlank()) {
            if (!sameTrack) persistArtworkPath(null)
            if (!sameTrack && lastPublishedSignature != null) {
                Log.i(TAG, "Clearing previous Discord activity while waiting for new track metadata")
                clearDiscordActivity("waiting for new track metadata")
                persistArtworkPath(null)
            }
            activeSnapshot = snapshot
            saveState(artworkPresenceStatus(snapshot, "YouTube Music - waiting for track metadata"), snapshot, sharing = true)
            return
        }

        activeSnapshot = snapshot
        val request = ++artworkRequest
        val localArtwork = snapshot.cachedArtworkPath
        if (localArtwork != null) {
            persistArtworkPath(localArtwork)
        } else {
            // Do not leave the previous track's cached image visible while new artwork
            // is being read or downloaded (or if the new image cannot be cached).
            persistArtworkPath(null)
            if (snapshot.artworkUri.isNotBlank() || snapshot.artworkBitmap != null) {
                artworkCache.cache(snapshot.artworkUri, snapshot.artworkBitmap, snapshot.trackKey) { path ->
                    main.post {
                        if (request != artworkRequest || stopped.get()) return@post
                        if (path != null) {
                            val updatedSnapshot = activeSnapshot?.copy(cachedArtworkPath = path)
                            activeSnapshot = updatedSnapshot
                            persistArtworkPath(path)
                            updatedSnapshot?.let { saveState(artworkPresenceStatus(it), it, sharing = true) }
                        }
                    }
                }
            }
        }

        // The SDK has timestamp set/clear operations but no paused-timer mode. Discord
        // can keep interpolating the old start/end pair after a partial timestamp clear.
        // Match the reference extension's intentional idle behavior: retain the track in
        // our UI, hide Discord presence while paused/buffering, and republish a complete
        // activity from MediaSession's latest position when playback resumes.
        if (notPlaying) {
            Log.i(TAG, "Discord activity hidden: state=${snapshot.state}; track remains available in app UI")
            saveState(artworkPresenceStatus(snapshot), snapshot, sharing = true)
            return
        }

        val position = snapshot.currentPositionMs()
        val duration = snapshot.durationMs ?: 0L
        val (start, end) = if (position != null) {
            val startTime = (System.currentTimeMillis() - position).coerceAtLeast(1L)
            startTime to if (duration > 0L) startTime + duration else 0L
        } else 0L to 0L

        val signature = snapshot.activitySignature()
        if (signature != lastPublishedSignature) {
            lastPublishedSignature = signature
            if (sdkReady) {
                Log.i(TAG, "Discord artwork selection: source=${snapshot.artworkSource} urlPresent=${snapshot.discordArtworkUrl.isNotBlank()}")
                if (snapshot.discordArtworkUrl.isBlank() &&
                    snapshot.trackArtworkAvailable) {
                    Log.w(TAG, "Track artwork is available locally, but Discord assets require an HTTPS URL or registered asset; sending no image, so Discord may show the configured application icon")
                }
                Log.i(TAG, "Publishing complete Discord Listening activity: state=${snapshot.state} positionMs=${position ?: -1} startMs=$start endMs=$end")
                runCatching {
                    bridge.nativePublish(
                        snapshot.title,
                        snapshot.artist,
                        snapshot.album,
                        snapshot.discordArtworkUrl,
                        start,
                        end
                    )
                }.onFailure { Log.e(TAG, "Discord Rich Presence update failed", it) }
            } else {
                Log.e(TAG, "Discord Rich Presence not published: Social SDK client did not initialize")
            }
        } else {
            Log.d(TAG, "Skipping duplicate MediaSession activity update")
        }

        val playbackStatus = when (snapshot.state) {
            Playback.State.PLAYING -> "Sharing — Playing"
            Playback.State.PAUSED -> "Sharing — Paused"
            Playback.State.BUFFERING -> "Sharing — Buffering"
            else -> "Sharing"
        }
        val localArtworkNotice = if (snapshot.discordArtworkUrl.isBlank() &&
            snapshot.trackArtworkAvailable) {
            " — cover art is local; Discord needs an HTTPS artwork URL"
        } else ""
        val status = artworkPresenceStatus(snapshot, playbackStatus, localArtworkNotice)
        saveState(status, snapshot, sharing = true)
    }

    private fun artworkPresenceStatus(
        snapshot: Playback,
        playbackStatus: String = when (snapshot.state) {
            Playback.State.PLAYING -> "Sharing - Playing"
            Playback.State.PAUSED -> "Sharing - Paused (Discord activity hidden)"
            Playback.State.BUFFERING -> "Sharing - Buffering (Discord activity hidden)"
            else -> "Sharing"
        },
        localArtworkNotice: String = ""
    ): String {
        val localArtworkStatus = if (snapshot.cachedArtworkPath != null || snapshot.artworkBitmap != null ||
            snapshot.trackArtworkAvailable || localArtworkNotice.isNotBlank()) {
            "Local artwork available"
        } else {
            "No local artwork available"
        }
        val discordArtworkStatus = when (snapshot.artworkSource) {
            Playback.ArtworkSource.HTTPS_METADATA -> "Discord image: HTTPS artwork URL"
            Playback.ArtworkSource.YOUTUBE_THUMBNAIL -> "Discord image: derived YouTube thumbnail URL"
            Playback.ArtworkSource.QUEUE_ARTWORK -> "Discord image: matched MediaSession queue artwork URL"
            Playback.ArtworkSource.LOCAL_ONLY -> "Discord image unavailable (local artwork only)"
            Playback.ArtworkSource.NONE -> "Discord image unavailable (no artwork source)"
        }
        val status = "$playbackStatus | $localArtworkStatus | $discordArtworkStatus"
        return if (sdkReady) status else "Discord SDK unavailable | $status"
    }

    private var lastPublishedSignature: String? = null

    /** Clears only a submitted Discord activity; repeated paused callbacks do no work. */
    private fun clearDiscordActivity(reason: String) {
        if (lastPublishedSignature == null) return
        Log.i(TAG, "Clearing Discord Rich Presence: $reason")
        runCatching { bridge.nativeClear() }
            .onFailure { Log.e(TAG, "Discord Rich Presence clear failed: $reason", it) }
        lastPublishedSignature = null
    }

    private fun clearIfNoUsableState(reason: String) {
        clearDiscordActivity(reason)
        activeSnapshot = null
        lastPublishedSignature = null
        artworkRequest++
        persistArtworkPath(null)
        saveState("Sharing — $reason", null, sharing = true)
    }

    private fun persistArtworkPath(path: String?) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getString("artworkPath", null) == path) return
        prefs.edit().putString("artworkPath", path).apply()
        sendStateChanged()
    }

    private fun saveState(status: String, snapshot: Playback?, sharing: Boolean) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val title = snapshot?.title.orEmpty()
        val artist = snapshot?.artist.orEmpty()
        val album = snapshot?.album.orEmpty()
        val playbackState = snapshot?.state?.name.orEmpty()
        val track = listOfNotNull(snapshot?.title, snapshot?.artist?.takeIf(String::isNotBlank)).joinToString(" — ")
        val changed = prefs.getBoolean("enabled", false) != sharing ||
            prefs.getString("status", null) != status || prefs.getString("title", null) != title ||
            prefs.getString("artist", null) != artist || prefs.getString("album", null) != album ||
            prefs.getString("playbackState", null) != playbackState || prefs.getString("track", null) != track
        if (!changed) return
        prefs.edit()
            .putBoolean("enabled", sharing)
            .putString("status", status)
            .putString("title", title)
            .putString("artist", artist)
            .putString("album", album)
            .putString("playbackState", playbackState)
            .putString("track", track)
            .apply()
        if (sharing) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status))
        sendStateChanged()
    }

    private fun sendStateChanged() {
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
    }

    private fun notification(text: String): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PresenceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("YT Music Presence")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Stop sharing", stopIntent)
            .build()
    }

    private fun stopSharing(reason: String) {
        if (!stopped.compareAndSet(false, true)) return
        unregisterMediaSessionMonitoring()
        main.removeCallbacks(callbackPump)
        controllers.values.forEach { runCatching { it.controller.unregisterCallback(it.callback) } }
        controllers.clear()
        selectedToken = null
        activeSnapshot = null
        lastPublishedSignature = null
        artworkRequest++
        runCatching { bridge.nativeStop() }
            .onFailure { Log.e(TAG, "Discord SDK shutdown failed", it) }
        artworkCache.close()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("enabled", false)
            .putString("status", reason)
            .putString("title", "")
            .putString("artist", "")
            .putString("album", "")
            .putString("track", "")
            .putString("playbackState", "")
            .putString("artworkPath", "")
            .apply()
        sendStateChanged()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun unregisterMediaSessionMonitoring() {
        if (!listenerRegistered) return
        runCatching {
            sessionsListener?.let { manager?.removeOnActiveSessionsChangedListener(it) }
        }.onFailure { Log.w(TAG, "Could not unregister active-session listener", it) }
        sessionsListener = null
        manager = null
        listenerRegistered = false
    }

    private fun hasNotificationAccess(): Boolean = MediaSessionAccessListener.isEnabled(this)

    override fun onDestroy() {
        if (!stopped.get()) stopSharing("Sharing stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL = "music_presence"
        const val PREFS = "presence"
        const val ACTION_STATE_CHANGED = "top.bridgeapi.ytmusicpresence.STATE_CHANGED"
        const val ACTION_ACCESS_REVOKED = "top.bridgeapi.ytmusicpresence.ACCESS_REVOKED"
        const val ACTION_ACCESS_GRANTED = "top.bridgeapi.ytmusicpresence.ACCESS_GRANTED"
        private const val ACTION_STOP = "top.bridgeapi.ytmusicpresence.STOP"
        private const val NOTIFICATION_ID = 37
        private const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
        private const val CALLBACK_PUMP_INTERVAL_MS = 250L
        private const val TAG = "YTMusicPresence"

        fun requestStop(context: android.content.Context) {
            context.startService(Intent(context, PresenceService::class.java).setAction(ACTION_STOP))
        }
    }
}

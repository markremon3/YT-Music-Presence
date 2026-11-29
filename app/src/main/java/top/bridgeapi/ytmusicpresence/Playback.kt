package top.bridgeapi.ytmusicpresence

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log

/** Immutable snapshot of one YouTube Music MediaSession callback. */
data class Playback(
    val sessionToken: android.media.session.MediaSession.Token,
    val trackKey: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUri: String,
    val discordArtworkUrl: String,
    val artworkSource: ArtworkSource,
    val trackArtworkAvailable: Boolean,
    val cachedArtworkPath: String?,
    val artworkBitmap: android.graphics.Bitmap?,
    val state: State,
    val positionMs: Long?,
    val durationMs: Long?,
    val speed: Float,
    val positionUpdatedAtElapsedMs: Long
) {
    enum class State { PLAYING, PAUSED, BUFFERING, STOPPED, NONE }
    enum class ArtworkSource { HTTPS_METADATA, YOUTUBE_THUMBNAIL, QUEUE_ARTWORK, LOCAL_ONLY, NONE }

    fun currentPositionMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long? {
        val base = positionMs?.takeIf { it >= 0L } ?: return null
        val advanced = if (state == State.PLAYING && positionUpdatedAtElapsedMs > 0L) {
            val elapsed = (nowElapsedMs - positionUpdatedAtElapsedMs).coerceAtLeast(0L)
            val playbackSpeed = speed.takeIf(Float::isFinite) ?: 1f
            (elapsed * playbackSpeed).toLong()
        } else 0L
        val position = (base + advanced).coerceAtLeast(0L)
        return durationMs?.takeIf { it > 0L }?.let { position.coerceAtMost(it) } ?: position
    }

    fun withMissingMetadataFrom(previous: Playback?): Playback {
        if (previous == null) return this
        val artworkReferenceChanged = artworkUri.isNotBlank() && artworkUri != previous.artworkUri
        val bitmapChanged = artworkBitmap != null &&
            (previous.artworkBitmap == null || artworkBitmap.generationId != previous.artworkBitmap.generationId)
        val artworkChanged = artworkReferenceChanged || bitmapChanged
        return copy(
            title = title.ifBlank { previous.title },
            artist = artist.ifBlank { previous.artist },
            album = album.ifBlank { previous.album },
            artworkUri = if (bitmapChanged && artworkUri.isBlank()) "" else artworkUri.ifBlank { previous.artworkUri },
            // A bitmap/content-URI refresh does not invalidate an already usable public
            // URL for this same track; keep it unless a new public URL is supplied.
            discordArtworkUrl = discordArtworkUrl.ifBlank { previous.discordArtworkUrl },
            artworkSource = if (discordArtworkUrl.isBlank() && previous.discordArtworkUrl.isNotBlank()) {
                previous.artworkSource
            } else artworkSource,
            trackArtworkAvailable = trackArtworkAvailable || previous.trackArtworkAvailable,
            cachedArtworkPath = if (artworkChanged) cachedArtworkPath else cachedArtworkPath ?: previous.cachedArtworkPath,
            artworkBitmap = if (artworkChanged) artworkBitmap else artworkBitmap ?: previous.artworkBitmap,
            durationMs = durationMs?.takeIf { it > 0L } ?: previous.durationMs
        )
    }

    fun activitySignature(): String = listOf(
        sessionToken.hashCode(), trackKey, title, artist, album, discordArtworkUrl,
        state.name, positionMs ?: -1L, positionUpdatedAtElapsedMs, durationMs ?: -1L, speed
    ).joinToString("|")

    companion object {
        private data class QueueArtworkCandidate(val url: String, val matchMethod: String)

        fun from(controller: MediaController): Playback? {
            if (controller.packageName != YOUTUBE_MUSIC_PACKAGE) return null
            val playback = controller.playbackState
            val metadata = controller.metadata
            val description = metadata?.description
            val state = playback?.state?.toPresenceState() ?: State.NONE
            val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
                .ifBlank { description?.title?.toString().orEmpty().trim() }
            val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
                .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty().trim() }
                .ifBlank { description?.subtitle?.toString().orEmpty().trim() }
            val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty().trim()
                .ifBlank { description?.description?.toString().orEmpty().trim() }
            val mediaId = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
            val descriptionMediaId = description?.mediaId.orEmpty()
            val metadataMediaUri = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI).orEmpty()
            val descriptionMediaUri = description?.mediaUri?.toString().orEmpty()
            val trackKey = mediaId.takeIf(String::isNotBlank)
                ?: descriptionMediaId.takeIf(String::isNotBlank)
                ?: title
            val artUri = metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI).orEmpty()
            val albumArtUri = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI).orEmpty()
            val displayIconUri = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI).orEmpty()
            val descriptionIconUri = description?.iconUri?.toString().orEmpty()
            val artBitmap = runCatching { metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART) }.getOrNull()
            val albumArtBitmap = runCatching { metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) }.getOrNull()
            val displayIconBitmap = runCatching { metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) }.getOrNull()
            val queue = runCatching { controller.queue }.getOrNull()

            logSessionDiagnostics(controller, metadata, description, playback, queue)

            // Only use track/album metadata fields here. MediaDescription's icon can be
            // the player's static app logo, which must not masquerade as album artwork.
            val uri = sequenceOf(artUri, albumArtUri)
                .firstOrNull(String::isNotBlank).orEmpty()
            val bitmap = sequenceOf(artBitmap, albumArtBitmap, displayIconBitmap)
                .firstOrNull { it != null }
            val hasTrackArtworkBitmap = artBitmap != null || albumArtBitmap != null || displayIconBitmap != null
            // Preserve existing track-art URI priority. The display/description icon URIs
            // are only considered if their hosts are known public image CDNs because those
            // fields can refer to a static player icon rather than this track's artwork.
            val suppliedDiscordImageUri = sequenceOf(artUri, albumArtUri)
                .firstOrNull(::isUsableDiscordImageUrl).orEmpty()
                .ifBlank {
                    sequenceOf(displayIconUri, descriptionIconUri)
                        .firstOrNull(::isRecognizedPublicArtworkUrl).orEmpty()
                }
            val videoIdSources = listOf(
                "MediaMetadata.mediaUri" to metadataMediaUri,
                "MediaDescription.mediaUri" to descriptionMediaUri,
                "MediaMetadata.mediaId" to mediaId,
                "MediaDescription.mediaId" to descriptionMediaId
            )
            val videoMatch = videoIdSources.firstNotNullOfOrNull { (source, value) ->
                extractYouTubeVideoId(value)?.let { source to it }
            }
            val unverifiedMediaIdPresent =
                (mediaId.isNotBlank() && extractYouTubeVideoId(mediaId) == null) ||
                    (descriptionMediaId.isNotBlank() && extractYouTubeVideoId(descriptionMediaId) == null)
            val videoId = videoMatch?.second.orEmpty()
            val derivedThumbnail = suppliedDiscordImageUri.isBlank() && videoId.isNotBlank()
            val derivedThumbnailUrl = videoId.takeIf(String::isNotBlank)
                ?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }
                .orEmpty()
            val queueArtwork = findQueueArtworkUrl(
                queue = queue,
                playback = playback,
                currentTitle = title,
                currentArtist = artist,
                currentAlbum = album,
                currentMediaId = mediaId
            )
            val queueArtworkSelected = suppliedDiscordImageUri.isBlank() &&
                derivedThumbnailUrl.isBlank() && queueArtwork != null
            val discordImageUri = suppliedDiscordImageUri
                .ifBlank { derivedThumbnailUrl }
                .ifBlank { queueArtwork?.url.orEmpty() }
            if (queueArtworkSelected) {
                Log.i(TAG, "Queue artwork selected using ${queueArtwork?.matchMethod}; URL omitted for privacy")
            }
            val hasTrackArtwork = artUri.isNotBlank() || albumArtUri.isNotBlank() || hasTrackArtworkBitmap
            val artworkSource = when {
                suppliedDiscordImageUri.isNotBlank() -> ArtworkSource.HTTPS_METADATA
                derivedThumbnail -> ArtworkSource.YOUTUBE_THUMBNAIL
                queueArtworkSelected -> ArtworkSource.QUEUE_ARTWORK
                hasTrackArtwork -> ArtworkSource.LOCAL_ONLY
                else -> ArtworkSource.NONE
            }
            val cacheUri = if (bitmap == null && discordImageUri.isNotBlank()) discordImageUri else uri
            Log.d(
                TAG,
                "Artwork selected: source=$artworkSource videoIdSource=${videoMatch?.first ?: "none"} " +
                    "artBitmap=${artBitmap != null} albumArtBitmap=${albumArtBitmap != null} " +
                    "displayIconBitmap=${displayIconBitmap != null} " +
                    "artUri={${safeUriSummary(artUri)}} albumArtUri={${safeUriSummary(albumArtUri)}} " +
                    "displayIconUri={${safeUriSummary(displayIconUri)}} descriptionIconUri={${safeUriSummary(descriptionIconUri)}} " +
                    "mediaUri={${safeUriSummary(metadataMediaUri)}} descriptionMediaUri={${safeUriSummary(descriptionMediaUri)}} " +
                    "metadataMediaIdPresent=${mediaId.isNotBlank()} descriptionMediaIdPresent=${descriptionMediaId.isNotBlank()} " +
                    "unverifiedMediaIdIgnored=$unverifiedMediaIdPresent " +
                    "discordUrlAvailable=${discordImageUri.isNotBlank()}"
            )
            val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0L }
            val rawPosition = playback?.position?.takeIf { it >= 0L }
            return Playback(
                sessionToken = controller.sessionToken,
                trackKey = trackKey,
                title = title,
                artist = artist,
                album = album,
                artworkUri = cacheUri,
                discordArtworkUrl = discordImageUri,
                artworkSource = artworkSource,
                trackArtworkAvailable = hasTrackArtwork,
                cachedArtworkPath = null,
                artworkBitmap = bitmap,
                state = state,
                positionMs = rawPosition,
                durationMs = duration,
                speed = playback?.playbackSpeed ?: 1f,
                positionUpdatedAtElapsedMs = playback?.lastPositionUpdateTime ?: 0L
            )
        }

        private fun Int.toPresenceState(): State = when (this) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING -> State.PLAYING
            PlaybackState.STATE_PAUSED -> State.PAUSED
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> State.BUFFERING
            PlaybackState.STATE_STOPPED,
            PlaybackState.STATE_ERROR -> State.STOPPED
            else -> State.NONE
        }

        private fun isUsableDiscordImageUrl(value: String): Boolean {
            if (value.length !in 1..300 || value.any { it.isWhitespace() || Character.isISOControl(it) }) return false
            return runCatching {
                val uri = Uri.parse(value)
                uri.scheme.equals("https", ignoreCase = true) &&
                    !uri.host.isNullOrBlank() && !uri.authority.orEmpty().contains('@')
            }.getOrDefault(false)
        }

        private fun isRecognizedPublicArtworkUrl(value: String): Boolean {
            if (!isUsableDiscordImageUrl(value)) return false
            val host = runCatching { Uri.parse(value).host?.lowercase().orEmpty() }.getOrDefault("")
            return isRecognizedPublicImageHost(host)
        }

        private fun isRecognizedPublicImageHost(host: String): Boolean =
            host == "i.ytimg.com" ||
                host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
                host == "ggpht.com" || host.endsWith(".ggpht.com")

        /** Logs only key names/types and safe flags; values and opaque IDs are never emitted. */
        private fun logSessionDiagnostics(
            controller: MediaController,
            metadata: MediaMetadata?,
            description: android.media.MediaDescription?,
            playback: PlaybackState?,
            queue: List<android.media.session.MediaSession.QueueItem>?
        ) {
            val metadataFields = metadata?.let { currentMetadata ->
                currentMetadata.keySet().sorted().joinToString(",") { key ->
                    "${safeKeyName(key)}:${metadataValueType(currentMetadata, key)}"
                }
            }.orEmpty().ifBlank { "none" }
            Log.i(TAG, "MediaSession diagnostic metadataFields=[$metadataFields]")

            logBundleDiagnostics("controllerExtras", runCatching { controller.extras }.getOrNull())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val sessionInfo = runCatching { controller.sessionInfo }.getOrNull()
                logBundleDiagnostics("sessionInfo", sessionInfo)
            } else {
                Log.i(TAG, "MediaSession diagnostic sessionInfo=sdk_unsupported")
            }
            logBundleDiagnostics("playbackStateExtras", runCatching { playback?.extras }.getOrNull())
            logBundleDiagnostics("descriptionExtras", runCatching { description?.extras }.getOrNull())
            logDescriptionUris("currentDescription", description)
            val activeQueueItemIdKnown = playback?.activeQueueItemId
                ?.let { it != android.media.session.MediaSession.QueueItem.UNKNOWN_ID.toLong() } == true
            Log.i(TAG, "MediaSession diagnostic activeQueueItemIdKnown=$activeQueueItemIdKnown")

            if (queue == null) {
                Log.i(TAG, "MediaSession diagnostic queue=unavailable")
            } else {
                // Inspect every entry but aggregate identical safe summaries to avoid
                // logging queue IDs, track text, URI paths, or an unbounded line per item.
                val summaries = linkedMapOf<String, Int>()
                queue.forEach { item ->
                    val itemDescription = item.description
                    val summary = buildString {
                        append("queueIdType=Long;queueIdKnown=${item.queueId != android.media.session.MediaSession.QueueItem.UNKNOWN_ID.toLong()}")
                        append(";mediaIdType=String;mediaIdPresent=${!itemDescription.mediaId.isNullOrBlank()}")
                        append(";titlePresent=${!itemDescription.title.isNullOrBlank()}")
                        append(";subtitlePresent=${!itemDescription.subtitle.isNullOrBlank()}")
                        append(";descriptionPresent=${!itemDescription.description.isNullOrBlank()}")
                        append(";iconBitmapPresent=${itemDescription.iconBitmap != null}")
                        append(";mediaUri=").append(safeUriSummary(itemDescription.mediaUri?.toString()))
                        append(";iconUri=").append(safeUriSummary(itemDescription.iconUri?.toString()))
                        append(";extras=").append(bundleSummary(itemDescription.extras))
                    }
                    summaries[summary] = (summaries[summary] ?: 0) + 1
                }
                val summaryText = summaries.entries.joinToString(" | ") { (summary, count) -> "$summary x$count" }
                Log.i(TAG, "MediaSession diagnostic queueCount=${queue.size} itemSummaries=[${summaryText.ifBlank { "none" }}]")
            }
        }

        private fun findQueueArtworkUrl(
            queue: List<android.media.session.MediaSession.QueueItem>?,
            playback: PlaybackState?,
            currentTitle: String,
            currentArtist: String,
            currentAlbum: String,
            currentMediaId: String
        ): QueueArtworkCandidate? {
            if (queue.isNullOrEmpty()) return null

            fun titleOf(description: android.media.MediaDescription): String =
                description.title?.toString().orEmpty()
                    .ifBlank { safeDescriptionText(description, MediaMetadata.METADATA_KEY_TITLE) }

            fun artistOf(description: android.media.MediaDescription): String =
                safeDescriptionText(description, MediaMetadata.METADATA_KEY_ARTIST)
                    .ifBlank { safeDescriptionText(description, MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }
                    .ifBlank { description.subtitle?.toString().orEmpty() }

            fun albumOf(description: android.media.MediaDescription): String =
                safeDescriptionText(description, MediaMetadata.METADATA_KEY_ALBUM)
                    .ifBlank { description.description?.toString().orEmpty() }

            fun agreesWithCurrent(description: android.media.MediaDescription): Boolean {
                val queueTitle = titleOf(description).normalizedMatchText()
                val expectedTitle = currentTitle.normalizedMatchText()
                if (queueTitle.isNotBlank() && expectedTitle.isNotBlank() && queueTitle != expectedTitle) return false
                val queueArtist = artistOf(description).normalizedMatchText()
                val expectedArtist = currentArtist.normalizedMatchText()
                if (queueArtist.isNotBlank() && expectedArtist.isNotBlank() && queueArtist != expectedArtist) return false
                val queueAlbum = albumOf(description).normalizedMatchText()
                val expectedAlbum = currentAlbum.normalizedMatchText()
                if (queueAlbum.isNotBlank() && expectedAlbum.isNotBlank() && queueAlbum != expectedAlbum) return false
                return true
            }

            val activeQueueItemId = playback?.activeQueueItemId
                ?.takeIf { it != android.media.session.MediaSession.QueueItem.UNKNOWN_ID.toLong() }
            if (activeQueueItemId != null) {
                val activeItem = queue.singleOrNull { it.queueId == activeQueueItemId }
                if (activeItem != null && agreesWithCurrent(activeItem.description)) {
                    return activeItem.description.iconUri?.toString()
                        ?.takeIf(::isRecognizedPublicArtworkUrl)
                        ?.let { QueueArtworkCandidate(it, "activeQueueItemId") }
                }
            }

            val metadataId = currentMediaId.trim()
            val idMatches = if (metadataId.isNotBlank()) {
                queue.filter { it.description.mediaId?.trim() == metadataId }
            } else emptyList()
            if (idMatches.size == 1 && agreesWithCurrent(idMatches.single().description)) {
                return idMatches.single().description.iconUri?.toString()
                    ?.takeIf(::isRecognizedPublicArtworkUrl)
                    ?.let { QueueArtworkCandidate(it, "sameSessionMediaId") }
            }

            val expectedTitle = currentTitle.normalizedMatchText()
            if (expectedTitle.isBlank()) return null
            val expectedArtist = currentArtist.normalizedMatchText()
            val expectedAlbum = currentAlbum.normalizedMatchText()
            val textualMatches = queue.filter { item ->
                val itemDescription = item.description
                if (titleOf(itemDescription).normalizedMatchText() != expectedTitle) return@filter false
                if (!agreesWithCurrent(itemDescription)) return@filter false
                val artistMatch = expectedArtist.isNotBlank() &&
                    artistOf(itemDescription).normalizedMatchText() == expectedArtist
                val albumMatch = expectedAlbum.isNotBlank() &&
                    albumOf(itemDescription).normalizedMatchText() == expectedAlbum
                if (expectedArtist.isNotBlank() || expectedAlbum.isNotBlank()) artistMatch || albumMatch
                else true
            }
            if (textualMatches.size != 1) return null
            val matchedDescription = textualMatches.single().description
            val candidate = matchedDescription.iconUri?.toString()
                ?.takeIf(::isRecognizedPublicArtworkUrl) ?: return null
            val method = when {
                expectedArtist.isNotBlank() && artistOf(matchedDescription).normalizedMatchText() == expectedArtist ->
                    if (expectedAlbum.isNotBlank() && albumOf(matchedDescription).normalizedMatchText() == expectedAlbum) "uniqueTitleArtistAlbum" else "uniqueTitleArtist"
                else -> "uniqueTitleAlbum"
            }
            return QueueArtworkCandidate(candidate, method)
        }

        private fun safeDescriptionText(description: android.media.MediaDescription, key: String): String =
            runCatching { description.extras?.getCharSequence(key)?.toString()?.trim().orEmpty() }
                .getOrDefault("")

        private fun String.normalizedMatchText(): String =
            trim().replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)

        private fun metadataValueType(metadata: MediaMetadata, key: String): String {
            when (key) {
                MediaMetadata.METADATA_KEY_ART,
                MediaMetadata.METADATA_KEY_ALBUM_ART,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON -> return "Bitmap"
                MediaMetadata.METADATA_KEY_DURATION,
                MediaMetadata.METADATA_KEY_YEAR,
                MediaMetadata.METADATA_KEY_TRACK_NUMBER,
                MediaMetadata.METADATA_KEY_NUM_TRACKS,
                MediaMetadata.METADATA_KEY_DISC_NUMBER,
                MediaMetadata.METADATA_KEY_BT_FOLDER_TYPE -> return "Long"
                MediaMetadata.METADATA_KEY_RATING,
                MediaMetadata.METADATA_KEY_USER_RATING -> return "Rating"
            }
            val text = runCatching { metadata.getText(key) }.getOrNull()
            if (text != null) return if (text is String) "String" else "CharSequence"
            if (runCatching { metadata.getBitmap(key) }.getOrNull() != null) return "Bitmap"
            if (runCatching { metadata.getRating(key) }.getOrNull() != null) return "Rating"
            val numeric = runCatching { metadata.getLong(key) }.getOrNull()
            if (numeric != null && numeric != 0L) return "Long"
            return "UnknownOrNull"
        }

        private fun logDescriptionUris(label: String, description: android.media.MediaDescription?) {
            if (description == null) {
                Log.i(TAG, "MediaSession diagnostic $label=absent")
                return
            }
            Log.i(
                TAG,
                "MediaSession diagnostic $label mediaIdPresent=${!description.mediaId.isNullOrBlank()} " +
                    "titlePresent=${!description.title.isNullOrBlank()} " +
                    "subtitlePresent=${!description.subtitle.isNullOrBlank()} " +
                    "descriptionPresent=${!description.description.isNullOrBlank()} " +
                    "iconBitmapPresent=${description.iconBitmap != null} " +
                    "mediaUri=${safeUriSummary(description.mediaUri?.toString())} " +
                    "iconUri=${safeUriSummary(description.iconUri?.toString())}"
            )
        }

        private fun logBundleDiagnostics(label: String, bundle: Bundle?) {
            Log.i(TAG, "MediaSession diagnostic $label=[${bundleSummary(bundle)}]")
        }

        private fun bundleSummary(bundle: Bundle?): String {
            if (bundle == null) return "absent"
            val entries = runCatching { bundle.keySet().sorted() }.getOrNull() ?: return "unreadable"
            if (entries.isEmpty()) return "empty"
            return entries.joinToString(",") { key ->
                val value = runCatching { bundle.get(key) }.getOrNull()
                val type = value?.javaClass?.simpleName ?: "null"
                val uriInfo = when (value) {
                    is Uri -> ";${safeUriSummary(value.toString())}"
                    is String -> safeUriSummary(value)?.let { ";$it" }.orEmpty()
                    else -> ""
                }
                "${safeKeyName(key)}:$type${if (value == null) ":present=false" else ":present=true"}$uriInfo"
            }.ifBlank { "empty" }
        }

        /** Never emits arbitrary authorities: only recognized CDN hostnames are named. */
        private fun safeUriSummary(value: String?): String {
            if (value.isNullOrBlank()) return "absent"
            val parsed = runCatching { Uri.parse(value) }.getOrNull() ?: return "present;scheme=invalid;recognizedPublicHttpsHost=false"
            val scheme = parsed.scheme?.lowercase()?.takeIf { it.matches(Regex("[a-z][a-z0-9+.-]{0,15}")) } ?: "other"
            val host = parsed.host?.lowercase().orEmpty()
            val recognized = scheme == "https" && parsed.userInfo.isNullOrEmpty() && isRecognizedPublicImageHost(host)
            return "present;scheme=$scheme;recognizedPublicHttpsHost=$recognized"
        }

        private fun safeKeyName(key: String): String {
            if (SENSITIVE_KEY_HINTS.containsMatchIn(key)) return "<redacted-sensitive-key>"
            return key.filter { it.isLetterOrDigit() || it in "._-" }.take(100).ifBlank { "<unnamed-key>" }
        }

        /** Accept only an actual YouTube URL identifying a video, never an opaque media ID. */
        private fun extractYouTubeVideoId(value: String): String? {
            val candidate = value.trim()
            val uri = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) return null
            if (uri.authority.orEmpty().contains('@')) return null
            val host = uri.host?.lowercase().orEmpty()
            val id = runCatching {
                when {
                    host == "youtu.be" && uri.pathSegments.size == 1 -> uri.pathSegments.single()
                    (host == "youtube.com" || host.endsWith(".youtube.com")) && uri.path == "/watch" ->
                        uri.getQueryParameter("v")
                    (host == "youtube.com" || host.endsWith(".youtube.com")) &&
                        uri.pathSegments.size == 2 && uri.pathSegments[0] in VIDEO_PATHS -> uri.pathSegments[1]
                    else -> null
                }
            }.getOrNull()
            return id?.takeIf(YOUTUBE_VIDEO_ID::matches)
        }

        private const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
        private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private val VIDEO_PATHS = setOf("shorts", "embed", "live")
        private val SENSITIVE_KEY_HINTS = Regex("(?i)(token|cookie|authorization|password|account|email|user.?id|session.?id)")
        private const val TAG = "YTMusicPresence"
    }
}

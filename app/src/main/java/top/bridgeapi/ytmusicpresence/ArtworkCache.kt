package top.bridgeapi.ytmusicpresence

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Caches artwork received from a MediaMetadata bitmap or its actual artwork URI. */
internal class ArtworkCache(context: Context) {
    private val appContext = context.applicationContext
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ytm-artwork-cache").apply { isDaemon = true }
    }

    fun cache(uriText: String, bitmap: Bitmap?, trackKey: String, onCached: (String?) -> Unit) {
        val key = uriText.takeIf(String::isNotBlank)
            ?: bitmap?.let { "bitmap:$trackKey:${it.generationId}:${it.width}x${it.height}" }
            ?: return onCached(null)
        executor.execute {
            val directory = File(appContext.cacheDir, "media-artwork")
            val destination = File(directory, "${sha256(key)}.img")
            val path = runCatching {
                if (destination.isFile && destination.length() > 0L) return@runCatching destination.absolutePath
                directory.mkdirs()
                val temp = File(directory, destination.name + ".tmp")
                temp.delete()
                val copied = when {
                    bitmap != null -> FileOutputStream(temp).use { output ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
                    }
                    else -> copyArtworkUri(uriText, temp)
                }
                if (!copied || temp.length() == 0L || temp.length() > MAX_ARTWORK_BYTES) {
                    temp.delete()
                    null
                } else {
                    if (!temp.renameTo(destination)) {
                        temp.copyTo(destination, overwrite = true)
                        temp.delete()
                    }
                    destination.absolutePath
                }
            }.onFailure { Log.w(TAG, "Could not cache MediaSession artwork", it) }.getOrNull()
            onCached(path)
        }
    }

    private fun copyArtworkUri(uriText: String, destination: File): Boolean {
        val uri = Uri.parse(uriText)
        var connection: HttpURLConnection? = null
        try {
            val input: InputStream = when (uri.scheme?.lowercase()) {
                "content", "file" -> appContext.contentResolver.openInputStream(uri) ?: return false
                "https" -> {
                    connection = URL(uriText).openConnection() as HttpURLConnection
                    connection?.connectTimeout = NETWORK_TIMEOUT_MS
                    connection?.readTimeout = NETWORK_TIMEOUT_MS
                    connection?.instanceFollowRedirects = true
                    connection?.connect()
                    val responseCode = connection?.responseCode ?: return false
                    if (responseCode !in 200..299) return false
                    connection!!.inputStream
                }
                else -> return false
            }
            input.use { source ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_ARTWORK_BYTES) return false
                        output.write(buffer, 0, count)
                    }
                }
            }
            return destination.isFile && destination.length() > 0L
        } finally {
            connection?.disconnect()
        }
    }

    fun close() {
        executor.shutdownNow()
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        private const val MAX_ARTWORK_BYTES = 15L * 1024L * 1024L
        private const val NETWORK_TIMEOUT_MS = 5_000
        private const val TAG = "YTMusicPresence"
    }
}

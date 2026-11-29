package top.bridgeapi.ytmusicpresence

/** Small JNI facade over the supplied Discord Social SDK C++ API. */
internal class DiscordBridge {
    external fun nativeStart(): Boolean
    external fun nativePump()
    external fun nativePublish(title: String, artist: String, album: String, artworkUrl: String, startMs: Long, endMs: Long)
    external fun nativeClear()
    external fun nativeStop()

    companion object {
        init { System.loadLibrary("ytmusic_presence") }
    }
}

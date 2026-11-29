package top.bridgeapi.ytmusicpresence

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.FrameLayout
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var accessStatus: TextView
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var album: TextView
    private lateinit var artwork: ImageView
    private lateinit var statusDot: View
    private lateinit var toggle: Button
    private var displayedArtworkPath: String? = null
    private var receiverRegistered = false

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) android.util.Log.i(TAG, "Notification permission declined; sharing can still run with Android's foreground-service notification behavior")
        startSharing()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == PresenceService.ACTION_STATE_CHANGED) refreshUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity(this) }
            .onFailure { android.util.Log.e(TAG, "Discord Social SDK Activity setup failed", it) }

        accessStatus = styledText(14f, COLOR_TEXT, bold = true)
        status = styledText(16f, COLOR_TEXT, bold = true)
        title = styledText(22f, COLOR_TEXT, bold = true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        artist = styledText(16f, COLOR_MUTED).apply { gravity = Gravity.CENTER }
        album = styledText(14f, COLOR_SUBTLE).apply { gravity = Gravity.CENTER }
        artwork = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(184.dp(), 184.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 16.dp()
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Album artwork"
            background = roundedBackground(COLOR_CARD, 18.dp())
            clipToOutline = true
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(10.dp(), 10.dp()).apply { marginEnd = 10.dp() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        toggle = Button(this).apply {
            isAllCaps = true
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            minimumHeight = 58.dp()
            stateListAnimator = null
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22.dp(), 18.dp(), 22.dp(), 24.dp())
            setBackgroundColor(COLOR_BACKGROUND)

            addView(styledText(12f, COLOR_ACCENT, bold = true).apply {
                text = "MUSIC PRESENCE"
                letterSpacing = 0.12f
            })
            addView(styledText(27f, COLOR_TEXT, bold = true).apply {
                text = "YT Music Presence"
                setPadding(0, 3.dp(), 0, 0)
            })
            addView(styledText(14f, COLOR_MUTED).apply {
                text = "Share what you’re listening to"
                setPadding(0, 3.dp(), 0, 18.dp())
            })

            val statusCard = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp(), 15.dp(), 16.dp(), 15.dp())
                background = roundedBackground(COLOR_CARD, 18.dp(), COLOR_STROKE)
            }
            val statusRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(statusDot)
                addView(status)
            }
            statusCard.addView(statusRow)
            addView(statusCard, verticalMargins(bottom = 16))

            val trackCard = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(18.dp(), 18.dp(), 18.dp(), 18.dp())
                background = roundedBackground(COLOR_CARD, 22.dp(), COLOR_STROKE)
            }
            trackCard.addView(artwork)
            title.setPadding(0, 0, 0, 0)
            trackCard.addView(title)
            artist.setPadding(0, 7.dp(), 0, 0)
            trackCard.addView(artist)
            album.setPadding(0, 4.dp(), 0, 0)
            trackCard.addView(album)
            addView(trackCard, verticalMargins(bottom = 16))

            toggle.text = "START SHARING"
            toggle.background = roundedBackground(COLOR_ACCENT, 18.dp())
            addView(toggle, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                58.dp()
            ).apply { bottomMargin = 20.dp() })

            val accessCard = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp(), 15.dp(), 16.dp(), 15.dp())
                background = roundedBackground(COLOR_INFO_CARD, 16.dp(), COLOR_STROKE)
            }
            accessCard.addView(styledText(11f, COLOR_ACCENT, bold = true).apply {
                text = "PERMISSION & PRIVACY"
                letterSpacing = 0.08f
            })
            accessStatus.setPadding(0, 8.dp(), 0, 0)
            accessCard.addView(accessStatus)
            accessCard.addView(styledText(13f, COLOR_MUTED).apply {
                text = "Notification Access lets Android expose active media sessions. This app reads only YouTube Music playback metadata and does not read notification contents."
                setPadding(0, 5.dp(), 0, 0)
            })
            addView(accessCard)
        }
        ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(root, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ))
            setContentView(this)
        }

        toggle.setOnClickListener { toggleSharing() }
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                stateReceiver,
                IntentFilter(PresenceService.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity(this) }
            .onFailure { android.util.Log.e(TAG, "Discord Social SDK Activity refresh failed", it) }
        val prefs = getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE)
        val waitingForAccess = prefs.getBoolean("pendingAccessStart", false)
        val accessEnabled = MediaSessionAccessListener.isEnabled(this)
        if (waitingForAccess) {
            prefs.edit().putBoolean("pendingAccessStart", false).apply()
            if (accessEnabled) startSharingWithNotificationPrompt()
            else android.widget.Toast.makeText(this, "Notification Access was not enabled. Sharing cannot detect YouTube Music without it.", android.widget.Toast.LENGTH_LONG).show()
        }
        refreshUi()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun toggleSharing() {
        val prefs = getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE)
        if (prefs.getBoolean("enabled", false)) {
            PresenceService.requestStop(this)
            return
        }
        if (!MediaSessionAccessListener.isEnabled(this)) {
            prefs.edit().putBoolean("pendingAccessStart", true).apply()
            showNotificationAccessExplanation()
        } else {
            startSharingWithNotificationPrompt()
        }
    }

    private fun showNotificationAccessExplanation() {
        AlertDialog.Builder(this)
            .setTitle("Allow Notification Access")
            .setMessage("Android requires Notification Access for this app to read active MediaSessions from YouTube Music. We filter by YouTube Music's package name and do not inspect notification text. Without access, playback cannot be detected and Discord presence cannot be updated.")
            .setPositiveButton("Open Settings") { _, _ -> openNotificationAccessSettings() }
            .setNegativeButton("Not now") { _, _ ->
                getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE).edit().putBoolean("pendingAccessStart", false).apply()
            }
            .show()
    }

    private fun openNotificationAccessSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            .onFailure {
                android.util.Log.e(TAG, "Could not open Notification Access settings", it)
                android.widget.Toast.makeText(this, "Open Android Settings and search for Notification Access.", android.widget.Toast.LENGTH_LONG).show()
                getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE).edit().putBoolean("pendingAccessStart", false).apply()
            }
    }

    private fun startSharingWithNotificationPrompt() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            AlertDialog.Builder(this)
                .setTitle("Show the sharing notification?")
                .setMessage("Notification permission is used for the persistent foreground-service notification and its Stop Sharing action. It is separate from Notification Access, which is required to detect music.")
                .setPositiveButton("Allow") { _, _ -> notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .setNegativeButton("Continue without it") { _, _ -> startSharing() }
                .show()
        } else startSharing()
    }

    private fun startSharing() {
        getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
        ContextCompat.startForegroundService(this, Intent(this, PresenceService::class.java))
        refreshUi()
    }

    private fun refreshUi() {
        val prefs = getSharedPreferences(PresenceService.PREFS, MODE_PRIVATE)
        val hasAccess = MediaSessionAccessListener.isEnabled(this)
        val isSharing = prefs.getBoolean("enabled", false)
        accessStatus.text = if (hasAccess) "Notification Access: Enabled" else "Notification Access: Required"
        status.text = if (isSharing) "Currently sharing" else "Not sharing"
        statusDot.background = circleBackground(if (isSharing) COLOR_GREEN else COLOR_STOPPED)
        title.text = prefs.getString("title", "").takeUnless { it.isNullOrBlank() } ?: "No active YouTube Music track"
        artist.text = prefs.getString("artist", "").orEmpty()
        album.text = prefs.getString("album", "").orEmpty()
        artist.visibility = if (artist.text.isNullOrBlank()) View.GONE else View.VISIBLE
        album.visibility = if (album.text.isNullOrBlank()) View.GONE else View.VISIBLE
        toggle.text = if (isSharing) "STOP SHARING" else "START SHARING"
        toggle.background = roundedBackground(if (isSharing) COLOR_BUTTON_STOP else COLOR_ACCENT, 18.dp())
        val path = prefs.getString("artworkPath", null)
        if (path != displayedArtworkPath) {
            displayedArtworkPath = path
            val bitmap = path?.let { imagePath ->
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(imagePath, bounds)
                    val largestSide = maxOf(bounds.outWidth, bounds.outHeight)
                    val sample = maxOf(1, (largestSide + 511) / 512)
                    BitmapFactory.decodeFile(imagePath, BitmapFactory.Options().apply { inSampleSize = sample })
                }.getOrNull()
            }
            artwork.setImageBitmap(bitmap)
            artwork.visibility = if (bitmap == null) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

    private fun styledText(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        includeFontPadding = false
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun roundedBackground(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius.toFloat()
        stroke?.let { setStroke(1.dp(), it) }
    }

    private fun circleBackground(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun verticalMargins(bottom: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = bottom.dp() }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "YTMusicPresence"
        private val COLOR_BACKGROUND = Color.rgb(15, 15, 18)
        private val COLOR_CARD = Color.rgb(25, 25, 30)
        private val COLOR_INFO_CARD = Color.rgb(21, 21, 25)
        private val COLOR_STROKE = Color.rgb(48, 48, 56)
        private val COLOR_TEXT = Color.rgb(247, 247, 250)
        private val COLOR_MUTED = Color.rgb(183, 183, 194)
        private val COLOR_SUBTLE = Color.rgb(147, 147, 159)
        private val COLOR_ACCENT = Color.rgb(255, 56, 69)
        private val COLOR_GREEN = Color.rgb(67, 211, 137)
        private val COLOR_STOPPED = Color.rgb(255, 83, 91)
        private val COLOR_BUTTON_STOP = Color.rgb(67, 37, 41)
    }
}

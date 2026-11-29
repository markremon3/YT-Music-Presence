# YT Music Presence

YT Music Presence is a native Android application that detects playback in the official YouTube Music app and publishes it as Discord Rich Presence using Discord's official Social SDK. Playback detection runs locally through Android MediaSession APIs; the app does not depend on PlayPresence or a separate playback service.

[Download YT Music Presence for Android](https://github.com/markremon3/YT-Music-Presence/releases/latest)
**Repository:** [`markremon3/YT-Music-Presence`](https://github.com/markremon3/YT-Music-Presence) *(repository creation is pending)*  
**APK downloads:** [GitHub Releases](https://github.com/markremon3/YT-Music-Presence/releases) *(no release APK is available yet)*  
**Bug reports and requests:** [GitHub Issues](https://github.com/markremon3/YT-Music-Presence/issues) *(available after repository creation)*

The original application source is licensed under the [MIT License](LICENSE). Third-party software remains under its own terms. In particular, Discord's proprietary Social SDK is not included in this repository and is not relicensed by the MIT notice.

## Features

- Monitors Android active media sessions while sharing is enabled.
- Accepts playback sessions only from YouTube Music's package, `com.google.android.apps.youtube.music`.
- Displays track title, artist, album, playback state, and locally cached artwork in the app.
- Publishes a Discord Listening activity with the track title, `By Artist`, album text, and playback timestamps while playback is active.
- Uses a supplied HTTPS image URL when available, with a carefully matched YouTube Music queue-artwork fallback.
- Clears Discord presence when playback stops, no usable session remains, or Notification Listener Access is revoked.
- Provides a foreground service and Stop Sharing controls in the app and service notification.

## Requirements

For the distributed app, you need:

- Android 8.0 (API 26) or newer. This is the configured minimum; the app has not been verified on every device or Android release.
- The official YouTube Music Android app.
- The official Discord Android app, signed in to the account whose activity should appear.
- Notification Listener Access enabled for YT Music Presence.

The project currently targets API 34. This configuration value is not a claim of compatibility testing on every Android version.

## Install the APK (for users)

The first tested and signed APK will be attached to the [GitHub Releases page](https://github.com/markremon3/YT-Music-Presence/releases) when the maintainer publishes it. **There is no release APK yet.** Installing a released APK does not require Android Studio, a computer, developer tools, or the Discord Social SDK.

1. Download `YT-Music-Presence.apk` from the release page to your Android phone.
2. Open the downloaded APK. If Android asks, allow your browser or file manager to install apps from this source, then return to the installer and confirm installation. Android may label this permission **Install unknown apps**.
3. Open YT Music Presence and tap **Start Sharing**.
4. On first use, the app explains why **Notification Listener Access** is needed and opens Android's settings. Enable access for YT Music Presence, then return to the app. The app checks the setting and continues the start flow.
5. On Android 13 and newer, the app may ask for **Notifications** permission. Allow it to show the persistent sharing notification and its **Stop sharing** action. You can continue without this optional permission; Android's foreground-service notification behavior may still be shown in system surfaces.
6. Start playback in YouTube Music. Keep the official Discord app installed and signed in to the account where you want the activity to appear.
7. Tap **Stop Sharing** in YT Music Presence or use **Stop sharing** in its notification when you are done.

### Permissions and access

| Access | Required? | Why |
| --- | --- | --- |
| Notification Listener Access | Yes | Lets Android expose active MediaSessions from other apps. The app filters for YouTube Music and reads playback metadata, not notification contents. |
| Notifications (`POST_NOTIFICATIONS`, Android 13+) | Optional | Controls notification display permission for the ongoing sharing service notification. It is separate from MediaSession access. |
| Internet | Yes, granted automatically by Android | Used by the Discord Social SDK and to let Discord retrieve an eligible HTTPS artwork image URL. No runtime prompt is shown. |
| Foreground service | Used while sharing | Keeps the user-started playback monitor active and provides a persistent service notification. Android handles this through the app's service; there is no separate runtime permission prompt for this manifest permission. |

The app does not request Accessibility access, root access, Discord credentials, or OAuth login.

## Discord Rich Presence

The app uses the public Discord Application ID configured in the native bridge. It communicates with the signed-in Discord Android client through the supplied Social SDK's Android presence transport. End users do not enter Discord credentials or tokens, perform OAuth login in this app, or create a Discord Developer application.

The activity is formatted as **Listening to YouTube Music**, with the track title, artist prefixed by **By**, album text where available, an album image URL when Discord can access one, and timestamps while playback is active. The app does not publish a bot presence.

### Playback behavior

- **Playing:** publishes the activity and timestamps derived from MediaSession position and duration.
- **Seeking or track change:** publishes updated position or track information.
- **Paused or buffering:** the current implementation clears the Discord activity to avoid showing a timer that continues moving incorrectly. Track details remain available in the app; presence is published again when playback resumes.
- **Stopped, no usable session, or revoked Notification Access:** clears Discord activity.

These behaviors describe the current source implementation. They have not been revalidated on every Android device or Discord client version.

## Album artwork

Android MediaSession can provide artwork as a local bitmap or URI. Discord cannot fetch an Android bitmap or `content://` URI, and this app does not upload artwork to an image-hosting service.

The app caches local artwork for its own UI. For Discord, it uses an accepted HTTPS image URL from YouTube Music metadata when one is available. If not, it may use a queue item's HTTPS `iconUri` only after matching that queue item to the current track. Matching prefers the active queue item ID and can use available track metadata; the app does not blindly use the first queue item. Candidate URLs are validated before publishing. If no usable URL is found, Discord receives no track image URL and may show the application's configured icon.

## Privacy

Playback is detected on-device. The app does not contact PlayPresence and does not send local album bitmap files to an image host. To display the activity, it sends track title, artist, album text, playback timestamps, and any selected HTTPS artwork URL to Discord through its Social SDK. Artwork URLs may identify images hosted by YouTube or other URL providers surfaced by YouTube Music.

The app requests Notification Listener Access because Android requires it to inspect other apps' active media sessions. It filters sessions to YouTube Music and does not inspect notification text. Current track details are also stored in app-private preferences for display in the app.

## Build from source (for developers)

Installing the released APK does not require any of the tools or SDK files in this section.

### Development requirements

- Android Studio.
- JDK 17.
- Android Gradle Plugin 9.2.1 and the included Gradle Wrapper (Gradle 9.4.1).
- Android SDK Platform 37.
- Android NDK 28.2.13676358.
- CMake 3.22.1.
- An authorized local copy of Discord Social SDK 1.11.24259 for this integration. See [Discord Social SDK setup](#discord-social-sdk-setup).

### 1. Obtain the Discord Social SDK

The proprietary SDK is intentionally excluded from this repository. Do not commit or mirror it. Each contributor must obtain an authorized SDK copy through Discord's Developer Portal. Discord's [official release notes](https://discord.com/developers/docs/social-sdk/release_notes.html) describe the download location: open an application for which you are authorized and use its **Discord Social SDK** section. Access is application-scoped; ask the maintainer or Discord for an authorized route if you cannot access the SDK for this integration.

Extract SDK version 1.11.24259 so the following file exists relative to the repository root:

```text
DiscordSocialSdk-1.11.24259/discord_social_sdk/lib/release/discord_partner_sdk.aar
```

The AAR supplies the Prefab package that CMake links as `discord_partner_sdk::discord_partner_sdk`. The CMake project is at `app/src/main/cpp/CMakeLists.txt`. Keep the SDK binaries unchanged and preserve the package's `License-Notices.txt` locally. The repository is not buildable from a fresh checkout until an authorized SDK copy is installed at the expected path.

### 2. Install Android build components

Use Android Studio's SDK Manager to install Android SDK Platform 37, NDK 28.2.13676358, and CMake 3.22.1. Ensure Android Studio uses JDK 17.

### 3. Build the debug APK

Open the repository root in Android Studio, allow Gradle sync to complete, then choose **Build > Build Bundle(s) / APK(s) > Build APK(s)**. The configured debug APK filename and output path are:

```text
app/build/outputs/apk/debug/YT-Music-Presence.apk
```

The Gradle Wrapper files are included. Do not commit the locally downloaded SDK, `local.properties`, generated build output, or signing material.

## Troubleshooting

- **No track appears:** confirm YouTube Music is playing, sharing is enabled, and Notification Listener Access is enabled for this app.
- **Android settings opened but sharing did not start:** return to YT Music Presence after granting access. If access was denied, press Start Sharing again and grant it.
- **Discord activity is missing:** make sure the official Discord Android app is installed and signed in, sharing is active, and the app has not been stopped by Android's foreground-service controls.
- **Artwork is missing in Discord:** the current track may expose only local artwork. Discord needs a usable HTTPS URL; local bitmap artwork remains available only inside this app.
- **Gradle reports that the Discord SDK AAR or Prefab package is missing:** check the SDK version and exact local directory structure above. Do not add the SDK binaries to Git.
- **The foreground-service notification is absent from the notification drawer on Android 13+:** grant `POST_NOTIFICATIONS`. Notification Listener Access is a separate required setting.
- **Build tools are missing:** install the exact SDK, NDK, CMake, and JDK versions listed above, then sync again.

## Known limitations and roadmap

Known limitations:

- Discord artwork depends on an accepted HTTPS image URL. Local-only artwork cannot be shown directly by Discord.
- Discord presence is cleared during pause and buffering; a frozen progress timer is not represented.
- The service currently declares the `dataSync` foreground-service type. Its fit for ongoing MediaSession monitoring needs platform and distribution-policy review before a Google Play release. The app currently targets API 34.
- A contributor needs authorized access to the proprietary Discord Social SDK to build from source.
- No screenshots, public release APK, community discussion URL, security contact, or project license has been supplied yet.

Planned investigation and contributions (not implemented features):

- Add genuine app and Discord activity screenshots supplied by the maintainer.
- Review foreground-service classification and target-SDK requirements for future Android releases.
- Expand device compatibility and regression testing.
- Add automated tests for metadata parsing and queue artwork matching where practical.

## Screenshots

Screenshots will be added when real images are supplied. See [`docs/assets/README.md`](docs/assets/README.md) for the requested assets.

- [SCREENSHOT PLACEHOLDER: Main application interface]
- [SCREENSHOT PLACEHOLDER: Discord Rich Presence activity]
- [SCREENSHOT PLACEHOLDER: Launcher icon preview]

## License and third-party software

Original application source is licensed under MIT; see [`LICENSE`](LICENSE). The Discord Social SDK is proprietary and omitted from Git. It must be obtained and used only as authorized by Discord, and its terms are separate from this project's MIT license. Other dependencies and third-party materials retain their own license terms. Do not redistribute raw Discord SDK files.

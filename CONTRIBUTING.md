# Contributing

Thank you for considering a contribution. Changes should preserve the app's existing playback and Discord behavior unless a focused issue and maintainer discussion explicitly approve otherwise.

## Development environment

Install Android Studio and configure:

- JDK 17.
- Android Gradle Plugin 9.2.1 and the included Gradle Wrapper (Gradle 9.4.1).
- Android SDK Platform 37.
- Android NDK 28.2.13676358.
- CMake 3.22.1.
- An authorized local Discord Social SDK 1.11.24259 download.

Open the repository root in Android Studio. Do not commit `local.properties`, IDE state, build output, signing files, backups, or the proprietary SDK.

## Discord Social SDK setup

The repository intentionally excludes Discord's proprietary SDK. Obtain your own authorized SDK copy through the Discord Developer Portal. Discord's [official release notes](https://discord.com/developers/docs/social-sdk/release_notes.html) describe downloading it from the **Discord Social SDK** section of an application for which you are authorized. SDK access is application-scoped; ask the project maintainer or Discord for an authorized way to access the SDK for this integration if needed.

Extract version 1.11.24259 so this path exists relative to the project root:

```text
DiscordSocialSdk-1.11.24259/discord_social_sdk/lib/release/discord_partner_sdk.aar
```

The AAR provides the Prefab package imported by `app/src/main/cpp/CMakeLists.txt`. Gradle references this AAR directly from `app/build.gradle.kts`. Keep the SDK binaries unchanged, do not commit them, and review the SDK package's `License-Notices.txt` for third-party notices. A fresh checkout cannot build until the authorized local SDK is installed.

## Build

Use Android Studio's SDK Manager to install the required Android SDK, NDK, and CMake versions, then sync Gradle. Build **Build > Build Bundle(s) / APK(s) > Build APK(s)**. The debug APK is expected at:

```text
app/build/outputs/apk/debug/YT-Music-Presence.apk
```

Before submitting, build locally and manually test any changed behavior on a device when possible. Do not include screenshots unless they are genuine project screenshots.

## Issues and pull requests

- Search existing issues before opening a new one.
- Use the issue templates and include concise reproduction steps, expected behavior, actual behavior, and Android/device details where relevant.
- For security vulnerabilities, follow [`SECURITY.md`](SECURITY.md), not a public issue.
- Keep pull requests focused and explain the user-visible effect and implementation scope.
- Link the related issue when one exists. For larger changes, discuss the approach before implementation.
- Do not include private data, signing credentials, proprietary SDK files, generated binaries, or unlicensed assets.

## Code expectations

- Preserve MediaSession filtering to `com.google.android.apps.youtube.music`.
- Preserve Notification Listener Access onboarding and foreground-service lifecycle behavior.
- Preserve queue artwork matching, URL validation, local artwork caching, and existing Discord SDK/JNI integration.
- Preserve play, pause, buffering, stop, and timestamp behavior unless a reviewed bug fix explicitly targets it.
- Avoid speculative rewrites, new dependencies, sensitive logging, or changes to the application/package ID and Discord Application ID.
- Keep user-facing documentation accurate and label unknown information as a placeholder.

# Varesa

Varesa is an Android anime discovery app built with Kotlin and Jetpack Compose. It includes live catalogue search and genre filters, an artwork gallery with fullscreen viewing, YouTube search handoff, local favourites and named collections, persistent display preferences, offline catalogue snapshots, cached artwork, and a resizable home-screen widget.

## Data sources and credentials

- Anime catalogue details and artwork come from [Kitsu's public API](https://hummingbird-me.github.io/api-docs/). Public catalogue reads do not require an API key or account. Varesa keeps recent catalogue snapshots and artwork on the device and shows cached titles when the network is unavailable.
- Video searches open YouTube or the browser. Showing YouTube results inside Varesa would require a YouTube Data API key and Google Cloud project. No key is bundled or required for the search handoff.
- Favourites, named collections, and settings are stored locally on the device.

## Build

Use JDK 17, Gradle 8.9, and Android SDK platform 35:

```sh
gradle --no-daemon assembleDebug testDebugUnitTest lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install it on a connected device with:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions runs the debug build, unit tests and Android lint on pushes and pull requests to `main`, then uploads the APK as the `Varesa-debug-apk` workflow artifact.

## Widget

Add the Varesa collection widget from the Android launcher’s widget picker. It shows the newest saved title and collection count and opens the Saved tab when tapped.

# ReelNest Android — v1.2.0 (reconstructed source)

ReelNest is an Android-first movie and series discovery/player project.

## Included in this source package
- Kotlin + Jetpack Compose Android application scaffold.
- Dark cinematic interface and animated glowing R intro.
- Main navigation for Home, Discover, Search, Movies, Series, My List, Add-ons and Settings.
- HTTPS-only add-on URL validation (validation only; no manifest installation yet).
- Media3 ExoPlayer dependencies for the player implementation phase.
- Android internet permission and cleartext traffic disabled.
- GitHub Actions workflow for Android debug APK builds.

## Current implementation status
This is a reconstructed starter project based on the agreed v1.2.0 feature notes. It is **not** the original recovered ZIP and it is **not yet a finished streaming app**.

Not yet connected/implemented:
- TMDB/Cinemeta metadata fetching and catalogue population.
- Add-on manifest download, parsing, compatibility checks and installation.
- Trakt OAuth and watch-history/progress/list synchronization.
- Full ExoPlayer screen, playback source integration and swipe brightness/volume gestures.
- Persistent watchlist and continue-watching storage.
- Production signing and release APK.

## Build
Open this folder in Android Studio with JDK 17 and Android SDK 35 installed, then sync Gradle and build the `app` debug variant.

The GitHub Actions workflow builds a debug APK on pushes and pull requests.

## Security notes
- Android cleartext HTTP traffic is disabled.
- Add-on URL validation accepts HTTPS only and rejects embedded credentials.
- Do not put TMDB or Trakt secrets in source control. Use a secure backend or local developer configuration.

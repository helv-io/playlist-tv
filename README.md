# Playlist TV

Turn any M3U playlist into Android TV Live TV channels, a Home screen preview row, multi-camera grid views, and a fast in-app player — configured from your phone with a QR code. Also includes an LG webOS app in `webos/`.

- **Android TV:** `minSdk 26`, `targetSdk 35`, `compileSdk 36` (Media3 ExoPlayer 1.11, Apache-2.0)
- **LG webOS:** webOS 5+ (`webos/`)
- **Home Assistant companion:** [Camera Channels](https://github.com/helv-io/ha-camera-channels) generates a dynamic M3U playlist with fresh HLS tokens and signed camera logos directly from Home Assistant.

## Features

- **Fresh tokens on every tune:** Stream URLs are not cached by default — every tune refetches the M3U playlist, resolves the channel by stable key (`tvg-id` → name → URL hash), and opens the fresh stream. Optional per-playlist caching is available when URLs are static.
- **Format support:** HLS (`.m3u8`), DASH (`.mpd`), progressive HTTP video/audio, RTSP (interleaved TCP), and MJPEG (`multipart/x-mixed-replace` / `image/jpeg`). Gzip/deflate responses are inflated automatically.
- **Phone setup via QR code:** The TV starts a LAN-only local HTTP server on a random high port with a per-session random token. Scan the QR code on your phone to add playlists, set auth/headers, reorder channels, and build grids without fighting the TV remote.
- **Multi-feed Grids:** Combine multiple feeds into a single channel (`2×2`, `1+2`, `3×3`, and more) with focus navigation and instant full-screen zoom.
- **Android TV integration:** Publishes channels to `TvInputService` / `TvContract` (Live TV) and to the Android TV / Google TV / Projectivy Home screen preview row with opportunistic last-frame thumbnails.
- **Privacy first:** No telemetry, no analytics, no cloud accounts. See [PRIVACY.md](PRIVACY.md).
- **Updates from GitHub:** The APKs on [GitHub Releases](https://github.com/helv-io/playlist-tv/releases) check GitHub for newer releases (at most once every 12 hours, or with **Check for updates** in Setup) and offer to download and install them. The Google Play build leaves this out and updates through Google Play.

## Building & Signing (Android TV)

Run unit tests:

```bash
./gradlew test
```

There are two build flavors that share the same `applicationId` (`tv.playlist.app`) and signing key:

- `github`: sideload APK published on GitHub Releases, with the in-app update check and `REQUEST_INSTALL_PACKAGES`.
- `play`: Google Play build (App Bundle), without the updater and without `REQUEST_INSTALL_PACKAGES`.

```bash
./gradlew testGithubDebugUnitTest testPlayDebugUnitTest
./gradlew assembleGithubRelease bundlePlayRelease
```

To produce signed release builds, supply signing credentials via a gitignored `keystore.properties` file in the repo root (or set `KEYSTORE_PROPERTIES=/path/to/keystore.properties`):

```properties
storeFile=/path/to/release.keystore
alias=playlist
storePassword=...
keyPassword=...
```

Or via environment variables: `KEYSTORE_FILE`, `KEY_ALIAS`, `KEYSTORE_PASSWORD`, `KEY_PASSWORD`.

## LG webOS

`webos/` contains the companion webOS app (`io.helv.playlisttv`) and its local setup service.

```bash
node webos/test/gzip-playlist.js
node webos/test/stills.js
node webos/test/grids.js
webos/package.sh
```

Install the resulting `.ipk` with `ares-install` or webOS Developer Mode.

## License

[MIT](LICENSE)

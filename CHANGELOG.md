# Changelog

## 1.3.1

- No changes. Test release for the in-app update check.

## 1.3.0

- Added `github` and `play` build flavors with the same app id and signing key.
- GitHub builds check GitHub Releases for updates on launch (at most once every 12 hours) and show an update banner on the Home screen when a newer version exists.
- GitHub builds add a **Check for updates** button in Setup that shows the installed version and downloads and installs a newer APK.
- Google Play builds do not include the updater or `REQUEST_INSTALL_PACKAGES`.
- Release workflow builds the GitHub APK on every `v*` tag and attaches it to the GitHub Release when signing secrets are configured.

## 1.2.2

- First public release.

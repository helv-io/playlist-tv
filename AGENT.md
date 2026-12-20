# Playlist TV

## Settings

`shared/settings.json` is the only list of settings. The TV screens and the phone page both render from it.

Every new setting must be added to that file and exposed in the mobile UI. The phone page lists every field for the current platform. A TV control is only a fallback, and only for fields marked `onTv`. Do not add a preference the phone cannot change.

`shared/theme.json` is the palette. The accent is purple (`#9040F0`). Use it for focus, buttons, and highlights. Text on that purple is white. Do not add decorative accent bars or stripes.

## Phone setup

The TV runs a local HTTP server on a random high port. The setup URL carries a random per-session token. Every request must present that token, and the peer must be on the LAN.

On webOS the server is the JS service `io.helv.playlisttv.service`, not the web app. It starts when the app subscribes and exits when the app closes. See the README for that lifecycle.

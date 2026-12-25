# Szybka TV

A fast, lightweight IPTV player for Android TV, split into Live TV, Movies and Series. The interface is in Polish.

- Works with playlists and with provider accounts; the kind is recognised automatically.
- Language, quality and year are read from the names, so one language choice narrows the whole list down.
- Versions of the same title are merged into one tile, and a channel that fails switches to another source.
- All traffic goes through Surfshark only (`data/Vpn.kt`). Without the tunnel every connection is refused.
  One question to the Surfshark server, also through the tunnel, confirms the connection and tells its country for the top bar.

## Building

`./gradlew testDebugUnitTest assembleRelease` (JDK 17+, Android SDK 36).

Every push to `master` runs the tests. When the repository variable `RELEASES_ENABLED` is `true` and the `versionName`
in `app/build.gradle.kts` has no release yet, it also builds, signs and publishes one. The signing key lives only in
the secrets of the `release` environment.

## Setting up

Everything can be typed on the TV or from a phone: "Ustawienia z telefonu" in Settings shows a QR code for a page
that works only in the home network and only while that screen is open. While Surfshark is connected, its "Discover on LAN"
switch has to be on.

An account can also be uploaded from a computer as `account.json` with the fields `name`, `url`, `user` and `pass`
to `/sdcard/Android/data/pl.szybkatv/files/`. The app reads the file at start and deletes it.

Pictures and descriptions from TMDB are optional. Enter a free key in Settings under "Zdjęcia i opisy", or put it in
`account.json` as `{"tmdb": "YOUR_KEY"}`. Without a key the app shows pictures and descriptions from the provider.

Hidden categories, row order and the other settings can be moved to another device: the phone page saves them to a file
and loads it back. The file never contains accounts, addresses or keys.

## When something fails

"Historia błędów" in Settings under "O aplikacji" lists recent errors with technical details. Addresses, logins,
passwords, keys and IP numbers are removed before anything is stored.

## Updates

Once a day the app checks the releases of this repository and installs a new version after the viewer's OK.
The check can be turned off in Settings under "O aplikacji".

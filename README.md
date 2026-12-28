# Szybka TV

A fast, lightweight IPTV player for Android TV, split into Live TV, Movies and Series. The interface is in Polish and English.

- Works with playlists and with provider accounts; the kind is recognised automatically.
- Language, quality and year are read from the names, so one language choice narrows the whole list down.
- Versions of the same title are merged into one tile, and a channel that fails switches to another source.
- Search also looks through the TV guide, up to a week ahead: a broadcast shows its channel, day and hour and has its own icon.
- The menu icon left of search opens a side panel with the content types and the names of the rows, the fixed ones first and then the categories by type; OK on a name puts that row at the top of the home screen.
- Home screens of all types wait ready in memory with their first rows and pictures, so a change of the type only shows one of them.
  The other rows get their content just before they come on screen.
- Search shows exact results first; similar words, for a query with a typo, come right after them.
- While a channel is playing, right on the remote opens the list of channels with what is on now.
- Left and right seek in a film: quick presses add up to one jump, and a held key glides and shows single frames of the passed places.
- Films and episodes are downloaded up to 15 minutes ahead to the disk, over the same single connection, so a short break in the
  network does not stop them. A lighter part of the bar shows how much is ready. With less than about 1.1 GB free, and for HLS and live TV, playback goes straight from the server.
- A held OK on an episode shows its description, date and length, when the account or TMDB has them.
- A future broadcast in the guide can have a reminder: a card two minutes before, also over other apps once the viewer allows it in Android.
- Films and series opened before show at once from stored data; the server only corrects them.
- While something is loading, search and details show moving grey shapes in its place, and a thin line above results means that more may come.
- Details and search show photos of the cast from TMDB; OK on a person lists everything with them on the playlists.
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

"Analiza odtwarzania" under "Odtwarzanie i napisy" lists what was played, every break in it and whose fault it was.
When the stream goes silent, the app asks servers other than the account's (Surfshark and TMDB) whether the internet works.
"Sieć" in the player and the same screen in settings draw the last 30 minutes: response times, download speed and breaks,
with every request and response below. This stays in memory only.
"Sprawdź teraz" checks the home network, Surfshark, the internet and the account server one after another.

## Updates

Once a day the app checks the releases of this repository and installs a new version after the viewer's OK.
The check can be turned off in Settings under "O aplikacji".

### Going back to an earlier version

"Wróć do poprzedniej wersji" in the same place lists up to two versions from before the installed one. The chosen one is
downloaded, its source, checksum, signature and version are checked, and it is installed over the present one, so accounts,
filters, favourites and history stay. The version that was left is not offered again, only a newer one. If an earlier version
could not open the present database, going back to it is blocked with an explanation.

When a new version does not start at all, the same file can be installed without the app:

1. On the TV open a browser and go to `https://github.com/rafalfigura/iptv/releases/latest`.
2. Under "Assets" download `szybka-tv-back-to-<version>.apk`, not `szybka-tv.apk`.
3. Open the file and confirm the update. Do not uninstall the app first, because that deletes its data.

The file has to come from the release that does not work. If a newer one is already there, install its `szybka-tv.apk` instead.
Files from the releases of the earlier versions themselves do not work here: Android refuses a lower version code.

Versions 0.1.3 and older do not know that they were gone back to. They download the version that was left once a day,
refuse it as older and note that in "Historia błędów". This ends with the next release.

### Version numbers

The version code follows from the name: 0.1.4 is 10400 and 0.1.5 is 10500. A release also builds the two versions before it from
their own tags, with the codes in between: 10401 for the first one back and 10402 for the second. Android then accepts them over
that release, and the next release over them. The rules are in `.github/release/back.py`; its tests run with
`python3 -m unittest discover -s .github/release`. A version with an older database number gets no such file.

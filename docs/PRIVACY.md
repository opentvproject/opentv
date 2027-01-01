# Privacy

OpenTV collects nothing. There is no analytics SDK, no crash reporter, no telemetry, and no
network call to any domain the project controls — because the project controls none.

This page lists **every** network destination the app can reach and what triggers each one, so
"it collects nothing" is checkable rather than a claim. It was last reconciled against the code
in `app/src/main/java/app/opentv/` for v0.21.0.

## What is stored, and where

Everything lives in this app's private storage on your device:

- Your provider's address, username and password (plaintext, see below)
- The address of your own media server (Plex, Jellyfin or Emby) and the token it gave this device,
  never the password you signed in with; for Plex, also the token for your account there
- Your SMB/NAS share address and password, if you set one up
- The channel, movie and series catalogue downloaded from your provider
- The guide (EPG)
- If you use Settings → TV tuner: the channels and programmes Android has from the tuner in your TV or box. Android asks
  you before OpenTV can read them. They are only compared with the guide you have, on the device
- Your favourites, hidden channels, resume positions and what you have watched
- A hashed parental PIN (never the PIN itself)
- If the app closes unexpectedly: a note of what happened, the last three at most. Nothing sends it. You can read it,
  send it or delete it under Settings → About. If you choose to report it, your own browser (on a TV, your phone's)
  opens a bug report on GitHub with the note filled in, and nothing leaves before you press the button there. The
  addresses, names and passwords OpenTV knows are taken out of what you are shown
- If you sign in to OpenSubtitles: your user name and password there and its token, in a private
  file of their own; and up to 200 subtitle files you have added to films and episodes
- For each profile signed in to Trakt: its access and refresh token, user name and two switches, in
  a private file of their own, and Trakt's last list of what was watched with what has been
  exchanged

The sign-ins to OpenSubtitles and Trakt are never part of a backup or of the device sync, and are
gone when you sign out or, for Trakt, remove the profile.

None of it is uploaded to the project. There is no account and no project server to upload it to.

### Android Backup is disabled

`android:allowBackup="false"`, with `fullBackupContent` and `dataExtractionRules` excluding every
domain. Android's own Auto Backup (and the device-to-device transfer on Android 12+) would
otherwise copy this private storage — provider credentials included — to the user's Google Drive.
That is the one route by which those credentials could leave the device without the user asking,
so it is closed.

### Backups you make yourself

Settings → Back up & restore writes a file to where you choose. It has your providers' logins and
your media servers' tokens in it only if you tick "Include provider logins", and then as plain text.

### Plaintext credentials, and why

The provider password is stored as written, in the app's SQLite database, and the SMB password in
SharedPreferences. Both are protected by Android's per-app sandbox, not by encryption at rest.
OpenTV does not encrypt them because the key would have to live on the same device, which moves
the problem rather than solving it; a proper keystore-backed store is the known next step.
What it does mean: **on a rooted device, or with physical access to an unlocked one, those
credentials are readable.** Treat the box accordingly.

## The Google Play build

The build published on Google Play is the same app with a few things removed: it never contacts
`api.github.com` (Play delivers its updates), it has no donation links (so never opens PayPal or
GitHub Sponsors), and it cannot install APKs. Everything else on this page applies to it unchanged.

## Every destination the app can contact

| Destination | When | What leaves the device |
|---|---|---|
| **Your provider** (Xtream Codes, M3U URL, or Stalker portal) | On every catalogue/guide/stream fetch, radio stations included | Your credentials, as the protocol requires. If you entered several servers for one login, the others get them too, once the one in use stops answering |
| **Your provider's image hosts** | When artwork loads | Only the image request; usually the provider, sometimes a CDN it chose |
| **Your own media server** (Plex, Jellyfin, Emby) | Only if you add one, and while you use it | Your user name and password once, to sign in to Jellyfin or Emby; from then on the token it gave. This device's name, the app's version and a random id, which the server lists under its devices. What is played and how far, and the ticks you put on or take off |
| **`plex.tv`, `clients.plex.tv`** | Only if you add a Plex server: while you link it, and later when it can't be found where it was or this device has changed networks | The code for linking, then the token Plex gave for your account; also this device's name, the app's version and the random id. You type your password on Plex's own website, never in OpenTV. A server that can't be reached directly is reached through Plex's relay |
| **Your HDHomeRun tuner** | Only if you add one | Which channel to send |
| **`api.hdhomerun.com`** | Only if you add a tuner, about once a day, for its guide | The key your tuner gives out for this, by which its maker knows the tuner |
| **Everything on your home network** | While the page for adding a server or tuner is open, while the list of TVs to cast to is open, while you look for a device to copy from, and when a tuner is no longer where it was | The question whether there is a Jellyfin or Emby server, an HDHomeRun tuner, a TV with Google Cast or DLNA, or an OpenTV that is sharing. While this device shares, it says so with its name |
| **The TV you cast to** | Only while you cast | The title, and an address on your phone where it gets the picture. See *Casting* below |
| **`auth.trakt.tv`, `api.trakt.tv`** | Only when a profile signs in under Settings → Trakt, and while it is signed in: as a film or episode plays, after a tick is put on or taken off, on opening the app if the last sync is over 30 minutes old, and on *Sync now* | Title, year, IMDb/TMDB number, season and episode, how far it was watched, when it was finished, the app's id and version, and the account's token. Not the provider's name, address or login, nor live TV or recordings |
| **`api.opensubtitles.com`** (`vip-api.opensubtitles.com` for their VIP members), **`www.opensubtitles.com`** | When you look for subtitles online or sign in; and as a film or episode starts without subtitles in your language, only if *Always show subtitles with films and episodes* is on | The title or its IMDb/TMDB number, year, season and episode, the language and the app's version. Your OpenSubtitles user name and password only when you sign in there |
| **`api.introdb.app`** | Only if *Look up missing intro times online* is on, as something starts whose intro isn't known | Its IMDb number, season and episode |
| **`api.github.com`** | When the app starts, at most every six hours, and if you tap *Check for updates* in About. With *Tell me about new versions* switched off it still looks, but only speaks up if a version is important. Not in the Google Play build | `GET /releases/latest`, User-Agent `OpenTV`. An update you agree to is then downloaded from GitHub |
| **`api.themoviedb.org`, `image.tmdb.org`** | Only if you add your own TMDB API key | The title/year being looked up and **your** key |
| **`epgshare01.online`, `raw.githubusercontent.com`** | Only if a built-in guide is enabled — which now requires you to accept a suggestion | The XMLTV request. No account, no identifier |
| **`speed.cloudflare.com`** | Only when you run the internet test in *Playback diagnostics* | A download of throwaway test data, to measure your connection. No account, no identifier |
| **Stremio add-ons you add** | What an add-on has: when you add it, and then at most once a day with Movies or Shows open. Its lists: when you open them. What there is to play: when you want to watch a title; for that every add-on is asked that has streams | What you open and search for in it, and the id of the title. The address of an add-on holds whatever you set up on its page, which can be a key |
| **Your NAS (SMB or NFS)** | Only if you set one up for recordings, sync or backups | Your SMB user name and password. NFS has none: the user and group number, if you gave one |
| **Your own other devices (LAN/Tailscale)** | Only while the web manager or device sync is open | See *Device sync* below |
| **`paypal.com` / `github.com/sponsors`** | Only if you tap the donate button | Nothing; it is an ordinary browser intent |
| **`plex.tv/link`, `trakt.tv`, `opensubtitles.com`** | Only if you open them from the sign-in pages or the subtitle search | Nothing but what those pages ask of you; also an ordinary browser intent |

There is no third-party SDK in the APK beyond the libraries any Android app ships (AndroidX,
Media3/ExoPlayer with FFmpeg's audio decoders, OkHttp, Coil, Room, SMBJ). None of them phone home on
their own in this configuration. Casting doesn't use Google's library.

### Guide feeds are opt-in

Earlier builds inferred a region from channel names and **switched the matching free guide on by
itself**, which meant a download from a third-party host the user never chose. Detection now only
produces a suggestion, shown in Settings → TV guide with *Turn it on* / *Not now*. No suggestion,
no request.

### Casting

The TV never gets your provider's address, because it would tell any device on the network that asks
what it is playing, and your login is part of that address. Your phone fetches the stream and serves
it on your own network, at an address with a random key in it, for as long as the cast lasts. A TV with
Google Cast shows it with Google's standard media player, which it loads from Google by itself. A TV
with DLNA uses a player of its own.

### Trakt

Signing in sends what the profile has finished before as well, unless *Send what I watch* is switched
off. What is finished while it is off is never sent. OpenTV uses Trakt but is not endorsed or
certified by Trakt.

### Radio

The name and logo of the station and the song, which comes inside the stream, are given to Android's
media controls. The lock screen, a headset or car, and apps you have allowed to read notifications
can show them.

### Sports

The Sports page is made on the device from the guide that is already there. Nothing is looked up.

### Device sync

**Watch history and favourites** in Settings → Sync with other devices exchanges favourites, hidden
channels, resume points and NAS recording metadata between two devices **on your own network**. Two
details worth knowing:

- **Stream URLs never travel.** An Xtream URL contains your username and password, so the bundle
  carries `SHA-256(url)` (truncated to 128 bits) instead. The receiving device resolves those keys
  against its own catalogue. Provider credentials are not in the bundle, hashed or otherwise.
- The transfer is plain HTTP on the LAN, gated by a six-digit code, private-address-only, and
  cancelled after repeated wrong codes. Treat it as "trusted wifi" only.

**Copy everything** on the same page is meant for setting up another device of your own, and does
include your provider logins. It is encrypted from one device to the other with a key that both work
out from an eight-digit code. The code itself isn't sent, and can't be found out by listening in. The
offer ends after five minutes or a few wrong codes. Whoever has the copy can use your subscriptions.

### Setting up from a phone, and the phone/laptop manager

The same shapes of guarantee: a page on the device itself, on a random high port, only while its
screen is open; requests from non-private addresses refused; and `Cache-Control: no-store`. What you
type goes straight to the device on your LAN.

- The setup page takes your provider's login only together with the six-digit code on the TV. Five
  wrong codes, or five minutes, and it closes.
- The manager has a random key in its address and closes after half an hour without use.

## Cleartext HTTP

The app allows plain HTTP (`usesCleartextTraffic="true"`). The overwhelming majority of IPTV
panels are HTTP-only; refusing them would make the app useless for most of the people it is for.

Be aware of what that means: **on an HTTP connection, your provider username and password are
sent unencrypted**, and anyone able to observe the network between you and your provider can read
them. This is a property of how these services are built, not of OpenTV. If your provider offers
an HTTPS endpoint, use it.

## Uninstalling

Removing the app removes the database, the preferences and everything in them. Because backup is
disabled, there is no copy to restore.

## Reporting a privacy problem

Open an issue. If it involves something you would rather not post publicly, say so in the issue
without the details and a maintainer will arrange somewhere better.

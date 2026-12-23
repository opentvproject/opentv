# Publishing OpenTV on Google Play

OpenTV has two builds from the same source:

| | `github` (default) | `play` |
|---|---|---|
| Where it's published | GitHub releases (APK) | Google Play (AAB) |
| Updates | Checks GitHub and installs the new APK itself | Through Google Play |
| Build command | `./gradlew assembleGithubRelease` | `./gradlew bundlePlayRelease` |

The release workflow builds both: the APK goes on the GitHub release, and the Play bundle is
kept as a workflow artifact (`opentv-play-vX.Y.Z.aab`) to upload in the Play Console.

## What the Play build leaves out, and why

These would get the app rejected, so the Play build drops them (`app/src/play/AndroidManifest.xml`
and `BuildConfig.PLAY_STORE`):

- **Self-updating and `REQUEST_INSTALL_PACKAGES`.** Play forbids an app updating itself outside
  Play or installing other APKs. The update check, the update prompt and the "Install page" link
  are hidden.
- **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.** Restricted to a short list of app types. The
  "Recording in the background" button opens the app's own settings page instead, where the user
  can set battery use to Unrestricted themselves.
- **`USE_EXACT_ALARM`.** For alarm-clock and calendar apps only. Scheduled recordings use
  `SCHEDULE_EXACT_ALARM` (which the user can grant) and fall back to an inexact alarm.
- **`USE_FULL_SCREEN_INTENT`.** For calls and alarms only. Reminders arrive as ordinary
  notifications.
- **Donation links (PayPal, GitHub Sponsors).** Play's payments policy doesn't allow payments
  outside Google Play billing. To earn on Play, make the app paid, or sell something through
  Play billing.
- **Recording's foreground service type** is `dataSync` (a stream written to storage) rather than
  `mediaPlayback`, so the declared type matches what it does.

Both builds target API 36, which Play requires of new apps and updates.

## Before the first upload — decisions only the owner can make

1. **The name.** "OpenTV" is a registered trademark of OpenTV, Inc. (part of Nagra / Kudelski),
   for television software. Google removes apps whose names infringe a trademark, often after
   a complaint rather than at review. Publishing on Play under a different name is the safe
   choice; the GitHub project can keep its name.
2. **The package name.** `app.opentv` can only be registered by one developer on Play. If the
   console says it's taken, the Play flavour needs its own `applicationId`.
3. **Personal or organisation account.** A *personal* account created after November 2023 must
   run a closed test with at least 12 testers, opted in for 14 days in a row, before it can
   publish to everyone. An *organisation* account (e.g. through a limited company, which needs a
   D-U-N-S number) doesn't have that requirement.
4. **Signing.** Play signs the app with its own key (Play App Signing); the upload key is
   separate. The Play build and the GitHub APK therefore have different signatures: someone who
   installed one can't update to the other without uninstalling first. Say so in the listing.

## The store listing — where IPTV apps usually get rejected

Google treats IPTV players as high-risk for piracy. Apps are approved when the listing makes it
plain that the app plays only what the user brings, and rejected when anything suggests
otherwise.

- **Screenshots and the feature graphic must not show real channels.** No broadcaster or
  channel logos (BBC, Sky, ITV, Prime, Pluto…), no stills from programmes or films, no real
  posters. Use a demo playlist with made-up channel names and plain artwork, or public-domain
  material such as Blender's open films (*Big Buck Bunny*, *Sintel*, *Tears of Steel*).
- **No brands in the title or description**: not Sky, Netflix, BBC, Fire TV, TiviMate, nor
  phrases like "free channels", "thousands of live channels", "watch premium TV".
- **Say what it is**: "A player for your own IPTV subscription. OpenTV includes no channels,
  films or other content; you need an Xtream Codes, M3U or Stalker service of your own."
- **Link the source and the licence** (GPL-3.0-or-later) in the description.
- **Two credits have to be in the description**, word for word, as the services ask for them. They
  are the exception to "no brands":
  - `Subtitles provided by OpenSubtitles.com`
  - `OpenTV uses Trakt but is not endorsed or certified by Trakt.`
- What the app connects to can be named once, as a plain fact: "Works with your own Plex, Jellyfin
  or Emby server, an HDHomeRun tuner and a Chromecast." Never in the title.

## Play Console forms

- **Privacy policy URL**: the published `docs/PRIVACY.md` (it covers the Play build).
- **Data safety**: no data is collected by the developer and nothing is shared with the developer.
  Provider, media server and NAS logins stay on the device and go only to the user's own provider,
  server and NAS at the user's request; the guide, TMDB, IntroDB and subtitle lookups are
  user-enabled requests to those services. What is watched goes to Trakt only after the user has
  signed in there, and to the user's own media server. `docs/PRIVACY.md` lists every destination.
  Encryption in transit: say "yes, where the user's provider supports HTTPS" — many IPTV panels
  are plain HTTP, which is why cleartext traffic is allowed.
- **Foreground services** (asked because the app targets Android 14+):
  - *Media playback* — the radio and casting. Nothing else uses it: films and channels stop with
    the screen, and picture-in-picture needs no service.
    - Description: "Radio stations from the user's own provider keep playing with the screen off or
      another app in front, controlled from the notification and lock screen. While casting, the
      phone passes the stream on to the Chromecast."
    - Impact: "If deferred, there is no sound when the user presses play. If interrupted, the
      station, or the picture on the television, stops."
    - Video: open Radio, tap a station, switch the screen off with the sound going on, use the
      controls on the lock screen, then "Switch off". And a short one of casting a channel, with the
      phone's screen off while the television plays on.
  - *Data sync* — downloading a film or episode for offline viewing, and recording a programme
    to storage. Include a short video of each.
- **Content rating (IARC)**: answer that users can reach unmoderated content from their own
  provider. Expect a high age rating; that is normal for players.
- **Target audience**: adults (18+). Don't tick any age group under 13.
- **App access**: give reviewers a way in. A login to a legal test playlist works, or state that
  the app opens on the provider screen and accepts any M3U URL. Reviewers must not be handed a
  subscription to unlicensed channels.
- **Android TV**: opt in under *Advanced settings → Form factors*, upload TV screenshots
  (1920×1080) and the 320×180 banner, and expect a separate TV quality review.

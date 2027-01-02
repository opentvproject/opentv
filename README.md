# OpenTV

**A free, open-source IPTV player for Android TV, Fire TV, phones and tablets** — now on Google Play, with a companion app for Apple TV, iPhone, iPad and Mac.

No account. No subscription. No server of ours between you and your provider.

**[Website](https://opentvproject.com/)** · [Everything it does](https://opentvproject.com/features/) · [Install](https://opentvproject.com/install/) · [Help and questions](https://opentvproject.com/help/)

[![Build](https://github.com/opentvproject/opentv/actions/workflows/build.yml/badge.svg)](https://github.com/opentvproject/opentv/actions/workflows/build.yml)
[![Downloads](https://img.shields.io/github/downloads/opentvproject/opentv/total?label=downloads&color=success)](https://github.com/opentvproject/opentv/releases)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![GitHub Sponsors](https://img.shields.io/badge/GitHub-Sponsors-ea4aaa.svg)](https://github.com/sponsors/legionnaireneyland)

---

> **Support OpenTV** — it's free and always will be. If it saved you from a dead "lifetime"
> app, you can chip in via **[GitHub Sponsors](https://github.com/sponsors/legionnaireneyland)**
> or **[PayPal](https://www.paypal.com/donate/?business=leetobin1982@gmail.com&item_name=Support+OpenTV&no_recurring=0&currency_code=GBP)**.
> Entirely optional; the app is never paywalled.

## Get OpenTV

| Device | Where | Status |
| --- | --- | --- |
| Android TV, Google TV, phones and tablets | **[Google Play](https://play.google.com/store/apps/details?id=app.opentv)** | Available now; new versions arrive there a little later |
| Android TV, Fire TV, phones and tablets | **[Download the APK](https://github.com/opentvproject/opentv/releases/latest)** (or [install guide](https://opentvproject.com/install/)) | Available now |
| Apple TV | **[Tobin TV on the App Store](https://apps.apple.com/app/id6841135471)** | Available now |
| iPhone, iPad and Mac | **[Tobin TV on the App Store](https://apps.apple.com/app/id6841135471)** | In Apple's review |
| iPhone, iPad, Apple TV and Mac (beta) | **[TestFlight](https://testflight.apple.com/join/cA4pm1Ad)** | Open beta: first 50 testers, free |

The Android app in this repository is free, open source under the GPL, and never paywalled,
whichever way you install it. The Play Store and GitHub builds are signed differently, so to
switch between them, uninstall one before installing the other.

**Tobin TV for Apple devices** is a separate app, written from scratch in Swift for Apple's
platforms. It is paid on the App Store, which covers Apple's developer fees and the extra work of
building and supporting a second app. It is not open source.

## Help OpenTV grow

OpenTV has no marketing budget. A few minutes of your time makes a real difference:

- **Leave an honest review.** A rating and a sentence on
  [Google Play](https://play.google.com/store/apps/details?id=app.opentv) or
  [the App Store](https://apps.apple.com/app/id6841135471) is the single biggest thing that helps
  other people find it. Bugs get fixed fastest when they're reported here as an issue, as well.
- **Join the Apple beta.** Tobin TV for iPhone, iPad, Apple TV and Mac is on TestFlight, open to
  the first 50 people: **[join here](https://testflight.apple.com/join/cA4pm1Ad)**. Install Apple's
  TestFlight app, open the link on your device, and add your own provider. Report what you find
  [here](https://github.com/opentvproject/opentv/issues/new/choose) or with TestFlight's
  "Send Beta Feedback".
- **Test the newest version and report what breaks.** Try it on your TV box or phone and
  [open an issue](https://github.com/opentvproject/opentv/issues/new/choose) with your device and
  what happened. Most fixes start as a report like that.
- **Star this repository** and mention OpenTV wherever people ask for an IPTV player.
- **Translate.** OpenTV speaks 31 languages; corrections from native speakers are very welcome.

## Why this exists

There is a recurring pattern in this corner of the app world. A promising IPTV player appears.
It looks good. It sells a "lifetime" subscription. The lifetime turns out to be shorter than
the buyer's — the developer burns out, or moves on, or simply stops replying, and everyone who
paid is left with an app that no longer works and no way to fix it.

The people affected are not helpless. They are often technical. What they lack is not skill
but *access*: the code is closed, so nobody else can pick it up.

OpenTV is the same category of app built so that cannot happen. The source is public and
GPL-licensed. If the current maintainers vanish tomorrow, anyone can fork it, build it and
keep it alive. That is the entire point.

**OpenTV is not a fork or a decompilation of any existing app.** It is written from scratch.

## What it does

- **Live TV** from Xtream Codes logins, Stalker portals and plain M3U/M3U8 playlists, several
  providers at once; if a login has several servers, on to the next when one is down
- **Your own server and tuner too** — films, shows and live TV from Plex, Jellyfin and Emby, and the
  channels of an HDHomeRun tuner, found on your network; also what a DVB tuner in or on your TV receives,
  if Android knows it (new, please tell us how it goes)
- **Cast to a Chromecast, a Google TV or a TV with DLNA** from your phone, channels included; the phone is
  then the remote control, subtitles and all
- **A guide that stays put** — XMLTV EPG that survives restarts and refreshes incrementally, with
  a live preview of the highlighted channel, guide search, extra XMLTV guides and time offsets; two to
  four hours at once, and a look of your choice
- **Multiview** — watch up to 4 channels at once, arrange them the way you like, and save your layouts
- **Pause and rewind live TV** (timeshift), plus **catch-up / archive** where your provider offers it
- **Zapping made for a remote** — type a channel number, jump back to the last channel, zap delay,
  skip channels that don't start, choose what the remote's buttons do in full screen (rewind and
  forward included), pressed or held, and which buttons you see over a channel
- **Recording (DVR)** — record to the box, a USB drive or your NAS (SMB or NFS); schedule from the
  guide; repeating time slots; series-link a whole show; play back in-app with full seeking
- **Programme reminders**, auto frame rate and playback speed
- **Movies and series** with resume, autoplay of the next episode, marks on the watched ones, skip intro
  and per-profile watch history; the timing and style of subtitles up to you, and a sound delay for lip sync
- **Stremio add-ons** you bring yourself — browse their lists, and play what they give links for
- **Radio** in a tab of its own, playing on with the screen off, and **Sports**: every match in your
  guide, day by day
- **Favourites, categories, search**, hiding channels, categories or whole languages, picture-in-picture,
  aspect control, and hand-off to an external player
- **Free sync between your own devices** — favourites, watch history and NAS recordings, over
  your wifi or Tailscale, with no server of ours; or copy everything to a new device, logins
  included, encrypted and behind a code; **backup and restore** to a file or your NAS
- **31 languages**, colour themes, a parental PIN, profiles, and self-updates (GitHub build)
- **D-pad first** — designed for a remote, works with a touchscreen
- **One APK** for Android TV, Fire TV, phones and tablets

## Screenshots

The live TV guide — programme grid, favourites, and a live preview. Every channel, programme and film in
these pictures is made up:

![OpenTV live TV guide](docs/screenshots/01-guide.png)

| Recordings: running, planned and finished | Sync between your own devices, no server of ours |
| :---: | :---: |
| ![Recordings in the library](docs/screenshots/02-recordings.png) | ![Sync between your own devices](docs/screenshots/03-cloud-sync.png) |
| Movies &amp; series | Settings |
| ![Movies](docs/screenshots/04-movies.png) | ![Settings](docs/screenshots/05-settings.png) |

Open source through and through — the About page carries the version, the licence and the links:

![About](docs/screenshots/06-about.png)

## What it deliberately does not do

- **No servers of ours, no web dashboard, no account.** Your provider credentials never leave
  your device, and syncing happens directly between your devices — or through your own NAS —
  never through a machine we run. This is a feature, not a gap — see
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the reasoning, and note that "sync your
  channel list to *our* servers" is precisely the feature whose hosting bill makes a one-off
  payment unsustainable.
- **No content.** OpenTV is a player. You bring a service you already pay for. The project has
  no affiliation with any provider and does not help you find one.

## Install

**→ [Install page](https://opentvproject.com/install/)** — step-by-step for Chromecast with
Google TV, Android TV boxes, Fire TV Sticks, and phones.

On a TV, the quickest route is the **[Downloader app](https://www.aftvnews.com/downloader/)** —
enter the code:

```
6398449
```

That code (or `aftv.news/6398449` in a browser) always points at the newest APK, so it never
goes stale. On a phone, the [install page](https://opentvproject.com/install/) is a
one-tap download. Or grab the APK straight from [Releases](../../releases).

Every release is built by GitHub Actions from a tagged commit, and the workflow that built it
is public — you can check the APK against the source, or rebuild it yourself, rather than
trusting anyone's word.

New to this? [SETUP.md](SETUP.md) walks through getting the repo, the install page and the
first build running.

## Build it yourself

```bash
git clone https://github.com/opentvproject/opentv.git
cd opentv
./gradlew assembleDebug
```

You need JDK 17+ and the Android SDK (API 35). Android Studio will fetch it for you. The debug
APK lands in `app/build/outputs/apk/github/debug/`. (`./gradlew assemblePlayDebug` builds the Google Play variant.)

Run the tests:

```bash
./gradlew :app:testGithubDebugUnitTest
```

## How it was built

OpenTV was written with **Claude**, Anthropic's AI assistant, working from a human's
direction — the design decisions, the priorities, the "no server, ever" rule, and every
review of what shipped were the maintainer's; Claude did the bulk of the drafting, wiring and
debugging against that direction.

That is relevant here for one specific reason: **it kept the project genuinely clean-room.**
Nothing was decompiled or copied from any existing IPTV app. The code was written from public
specifications (the Xtream Codes request format, the XMLTV and M3U formats, the Kodi catch-up
tags) and from describing how other apps *behave* as a user — never from their source. That is
the legal footing that lets anyone fork this and keep it alive, which is the whole point.

## Contributing

Please do. See [CONTRIBUTING.md](CONTRIBUTING.md).

The project is explicitly looking for people who own devices the maintainers do not. Most
"works for me" bugs in this category are device-specific — an Ugoos box, a first-gen ONN, a
Fire Stick Lite — and a bug report from someone who owns one is worth more than a week of
guessing. If a channel fails on your setup, [open an issue](../../issues/new/choose).

## Supporting the project

OpenTV is free and always will be. There is nothing to buy, no premium tier, and no lifetime
subscription — the failure mode this project was built in response to is a promise nobody
could keep, so we are not making one.

If it saves you money or annoyance and you want to say thanks, you can sponsor the project via
[GitHub Sponsors](https://github.com/sponsors/legionnaireneyland) or
[PayPal](https://www.paypal.com/donate/?business=leetobin1982@gmail.com&item_name=Support+OpenTV&no_recurring=0&currency_code=GBP)
— see [.github/FUNDING.yml](.github/FUNDING.yml). Tips fund nothing except spare-evening development;
nobody is owed a feature for one, and nothing is gated behind one.

## Licence

[GPL-3.0-or-later](LICENSE).

Chosen deliberately. GPL means anyone can take this code, but if they ship it they must ship
their source too. Nobody gets to close it, rebrand it, and sell a lifetime subscription on top
of work the community did for free.

## Legal

OpenTV is a media player, comparable to VLC. It ships with no channels, no playlists, and no
links to any. What you point it at, and whether you are entitled to, is between you and your
provider.

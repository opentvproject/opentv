# Architecture

This document explains the decisions that are not obvious from reading the code, and in
particular the ones made in direct response to how apps in this category typically fail.

## The shape of it

```
app/src/main/java/app/opentv/
├── core/           ServiceLocator — the whole dependency graph, one file
├── data/
│   ├── model/      Domain models, which double as Room entities
│   ├── db/         Room database and DAOs
│   ├── remote/     XtreamApi — the provider panel client
│   ├── parser/     M3uParser, XmltvParser — pure, streaming, heavily tested
│   ├── repo/       SourceRepository, CatalogRepository, EpgRepository
│   └── work/       SyncWorker — periodic background refresh
├── player/         PlayerController, PlaybackErrors
└── ui/             Compose screens and view models
```

Single module, single Gradle build. A multi-module setup would build faster in CI and is what
a team of ten would do. This is not a team of ten; it is a project whose survival depends on a
stranger with a broken channel being able to find the relevant code in under five minutes.

## No backend. At all.

OpenTV has no server. There is no account, no login, no cloud sync, no web dashboard for
editing your channel list from a browser.

This is the single most important architectural decision in the project, and it is worth being
explicit about why, because a web dashboard is a genuinely nice feature and users ask for it.

**A cloud dashboard has to be paid for every month, forever, per user.** An app funded by a
one-off payment or by donations cannot carry that. Every player that has tried has arrived at
the same place: the hosting bill grows with success, the revenue does not, and eventually the
servers go quiet — taking the app with them, because by then the app cannot start without
them. Users who paid discover that their "lifetime" purchase bought them a client for a
service that no longer exists.

So OpenTV stores everything on the device, in SQLite. The consequences are accepted honestly:

- Setting up a second TV means entering your details again. This is a real cost.
- Favourites and channel ordering do not follow you between devices.

And what is bought with it:

- The app costs nothing to run, so it cannot be switched off.
- Provider credentials never leave the device. Nobody has to trust the maintainers with them.
- It works with no internet connection to anything except your own provider.

If multi-device setup becomes painful enough, the answer is **export/import of a settings file**
— or, at most, optional sync through storage the *user* already owns and pays for. Never a
service the project has to fund.

## The EPG, and why it is written the way it is

A guide that quietly stops working is the defining bug of this app category. It is almost
always caused by the same implementation:

```
delete everything for this source
download the new guide
insert it
```

That is fine when it works. When the download stalls, the provider rate-limits, the box sleeps
mid-sync, or the XML is truncated, the user is left with an empty guide — and the only advice
anyone can give is "reinstall the app", which appears to help because it restarts the sync from
scratch. It fixes nothing. The next refresh fails the same way.

`EpgRepository` never deletes before it has the replacement:

1. Programmes are **upserted in batches of 500** as they stream out of the parser. The unique
   index on `(sourceId, epgChannelId, startUtcMillis)` makes this idempotent, so a sync that
   dies at 60% leaves 60% of a *fresher* guide — strictly better than what was there.
2. Pruning happens **by age** (`deleteEndedBefore`), never by source, and only **after** a sync
   reports success.
3. A failed sync leaves the previous guide completely intact and returns the reason.
4. A guide the viewer switches **off is hidden, not deleted**, so switching it back on needs no
   download. Every query that reads listings or guide channels to show or match them carries
   `GUIDE_ON` (in `Daos.kt`); a new one needs it too. Channels are matched again after each switch.
   What is hidden is still pruned by age, on every sync, even one in which nothing succeeds.
5. **Two guides that have a channel under the same id show it once.** The guides of two accounts with
   one provider do. The viewer's own guide goes first, then the providers', then the built-in ones, and
   the next one only fills in where the one before has nothing. That is `GUIDE_BEST`, and a query that
   reads programmes to show or record them needs it as well.

Guides are updated in one place, `GuideUpdates`: the refresh at launch, the one in the background and
the buttons in Settings → TV guide all put guides in its queue. They are downloaded one at a time, so
two updates never write the same guide at once, and the channels are matched when the queue is empty.
It belongs to the app and not to a screen, so leaving the page stops nothing. App code that wants fresh
guides asks it, and not `EpgRepository.syncAll`, which does the same steps without the queue.

`XmltvParser` streams via `XmlPullParser` and emits programmes to a callback. A week of guide
data for a large provider is comfortably 150 MB of XML; nothing about that fits in the heap of
a cheap TV stick, and `String`-based parsing is an OOM waiting to happen.

**Times are stored as UTC epoch millis, always.** `XmltvParser.parseXmltvTime` normalises the
`+0100`-style offsets that XMLTV uses, treats a missing offset as UTC rather than guessing the
device zone, and converts to local time only at draw time. `XmltvTimeTest` changes the JVM's
default zone between assertions specifically to catch the "works on my machine, an hour out on
yours" bug.

## Catalogue refresh preserves what the user did

`ChannelDao.replaceCatalogue` merges rather than wipes: it reads existing rows, carries
`favourite`, `hidden` and `sortIndex` across to the incoming rows by `streamId`, upserts, and
only then deletes channels the provider no longer lists.

This is why `M3uParser` works so hard to produce a **stable** `streamId` for playlists with no
`tvg-id` — an FNV-1a hash of the URL rather than `String.hashCode()`. An unstable id means
every refresh looks like a completely new set of channels, and the user's favourites silently
vanish.

## Adult content and merging: what is covered, and a known gap

Parental controls are **category based**: the user marks category groups adult, and the guide,
All channels and search hide them until the PIN unlocks the session. That filter runs on the
*lists*. Two things happen before it, and they are where a wrong merge could put an adult stream
in front of a child, so they are deliberately conservative:

- **Grouping.** `ChannelNameNormalizer` never strips an `XXX` prefix as a country code, so
  `XXX - Disney Channel` keeps its own group key and cannot fold into `Disney Channel`.
- **Guide matching.** `EpgMatcher` gives a name with a whole-word adult marker (`XXX`, `porn`,
  `adult`, `18+`, `erotic`) no guide match and keeps such names out of the index. It errs loud:
  a missing guide is an annoyance, a wrong one is not. The one exception is a name that cleans
  to exactly `Adult Swim`; `XXX Adult Swim` or `Adult Swim 18+` are still refused.

**Known gap (not fixed in the matcher change, and not introduced by it).**
`ChannelDao.variantsInGroup` collects every channel with the same group key across *all*
categories and does not check the adult-hidden set. Quality switching (`variants`) and the record
source picker (`recordSourceOptions`) use it. So if a mainstream channel and a channel in a
locked category ever share a group key, the switcher can land on the locked stream. Adult
channels with a plain brand name and no marker are protected only by their category being locked.
Both the query and the unfiltered grouping date from v0.3.0.

It is not fixed alongside the matcher because the fix changes playback paths, not matching: the
DAO query needs the locked category ids and the unlock state threaded through
`CatalogRepository.variants` and `recordSourceOptions`, with its own tests and its own
review. The intended fix is to drop locked-category channels from that group lookup unless the
session is unlocked. Until then, do not describe parental controls as covering quality variants.

## SQLite's bound-variable limit is a real constraint here

Two queries are written in a non-obvious way because of it, and both are marked in the code.

SQLite caps the number of bound variables in a statement — 999 on older Android versions,
32766 on newer. A real IPTV catalogue has thousands of channels and a large playlist has tens
of thousands. So neither of these works, despite being the natural thing to write:

- `DELETE FROM channels WHERE streamId NOT IN (:everyCurrentId)` — replaced by a sync-stamp
  comparison (`Channel.lastSeenMillis`), which has no limit.
- `SELECT * FROM programmes WHERE epgChannelId IN (:everyChannelId)` — replaced by a
  time-window query with grouping done in memory by the caller.

Both would pass every test written against a small synthetic dataset and fail on exactly the
providers where it matters most.

## Playback

`PlayerController` owns exactly one `ExoPlayer` for the lifetime of the screen and only ever
swaps its media item.

The naive implementation of "change channel" releases the player and builds a new one. On a
low-end box that is slow enough that a user holding channel-up queues several constructions and
teardowns, and the codec ends up in a state where nothing plays until the app is force-stopped.
That is the entire mechanism behind "changing channels too quickly causes streams to fail", and
it is self-inflicted.

So: requests are debounced (350 ms), an in-flight switch is cancelled the moment a newer one
arrives, and the player is `stop()`ed rather than released. Holding channel-up costs one actual
tune — the one you stopped on.

### Retries are tuned for IPTV, not for CDNs

ExoPlayer's default policy gives up almost immediately on a 403 or a 5xx. That is right for a
CDN and wrong here: a provider under load returns 403, 429 or 503 for a few seconds and then
serves the stream perfectly. Users experience the default as "this channel doesn't work" when
it demonstrably works on the second attempt.

`PlayerController` retries those with exponential backoff (500 ms doubling to 8 s, 5 attempts)
plus up to three silent restarts. `401`, `404` and `410` are **not** retried — those will not
fix themselves.

## Channels from a TV tuner

Android does the receiving. A television's own tuner, or a USB tuner whose maker has an app for it, puts its channels and
programmes into Android's TV provider. `data/antenna/` reads them there, with the `READ_TV_LISTINGS` permission, into
OpenTV's own tables as source `-2`. From then on the guide, the categories, Search and favourites treat them like any
other channel. There are no drivers in OpenTV, it never scans by itself, and none of this touches the network.

- **What is locked on the television stays out,** because in OpenTV the lock would be gone. Permission, lock and identity
  are checked again each time before tuning (`Antenna.resolve`), as a new scan may have changed all three.
- **What the viewer has chosen outlasts the tuner.** A scan takes every station away before it finds them again, a stick
  gets pulled out, a television locks a channel for an evening. So a station that Android doesn't have at the moment isn't
  deleted: `Antenna.replace` moves its row to source `-3`, which is in no list, and it comes back from there with its
  favourite, its name and its guide. If Android has none at all, everything stays as it is. Rows are recognised by the
  station's own numbers, as Android's change with every scan.
- **The tuner is no provider.** Its category has the same key in every language of the app (`TUNER_KEY`), so that locks and
  hidden categories hold. The channel keys stay among its channels, and backups and the sync between devices leave it out:
  another television has other stations.
- **The picture is Android's `TvView`, not ExoPlayer's** (`ui/player/AntennaVideo.kt`). There is no address that could be
  recorded, cast, tested or given to another player, so everything that hands on a stream has to ask `isAntenna` first.
- **There is often just one tuner.** Only the picture on the screen holds it. The refresh of the guide while nobody
  presses anything (`IdleGuide`) lets go of it at the next key.
- **Every try gets a view of its own.** When a tuner goes away, a `TvView` keeps its last picture for good, even if the
  tuner comes back. The view is also clipped to its frame: it cuts a hole into the window for the picture, and without
  the clip everything that was drawn before it would disappear.

## Memory ownership

The app is intended to run on low-memory TV devices, so large working sets have explicit owners
and release points:

- Coil uses a bounded memory cache and disk cache. Opaque artwork may decode as RGB_565; images
  with transparency retain their alpha channel.
- Full-screen players are screen-scoped. Their `PlayerController` and coroutine scope are
  released when the player screen leaves composition. Default playback buffers are bounded; DVR
  and guide preview use their own limits.
- The guide preview player is only constructed while preview is enabled. Disabling preview stops
  and releases it rather than keeping an idle decoder alive.
- Large guide/VOD state flows keep their current value while the screen is active, then clear the
  replay value after the five-second navigation grace period. Returning to a screen re-queries
  Room rather than keeping its previous full entity list indefinitely.
- Movies and Shows home-feed catalogues are loaded sequentially. A category grid queries only its
  selected category; it does not subscribe to the entire catalogue while home shelves are shown.

The EPG index is intentionally a time-window working set, currently 12 hours across enabled
feeds.

"Continue watching" goes by shows, not by episodes: `PlaybackPositionDao.lastOfShows` finds the episode
of each show that was played last, and `carryOn` works out where that leads for as many shows as the
row needs, with a few queries for each provider rather than for each show. So many episodes of one show
push nothing else out. What has been watched, in My Views, is the last 200 played and the last 200 ticked
off. Avoid adding arbitrary limits that silently discard a user's history.

### Errors say what to do

`PlaybackErrors` turns exceptions into sentences. `ERROR_CODE_IO_BAD_HTTP_STATUS` tells a user
nothing; "the account may already be streaming on another device, or the provider may be
blocking this app's User-Agent — you can change it in the source's advanced settings" tells them
what to try.

This matters more than it sounds. The alternative habit — hiding the error code because users
complained about seeing it — treats the symptom while the stream still fails, and removes the
only diagnostic the user had.

## Defensive parsing of Xtream responses

`XtreamApi` reads `JsonElement` by hand instead of deserialising into `@Serializable` data
classes, and every accessor returns null rather than throwing.

Xtream Codes is not a standard. Different panel builds return the same field as a number, a
quoted number, an empty string, `null`, or omit it. `stream_id` alone flips between `12345` and
`"12345"`. Strict deserialisation means one unusual field aborts the parse of the entire
catalogue, which the user experiences as "the app won't load my channels" with nothing to go on.

It is ugly. It is correct. Do not "clean it up" into typed models without a very large corpus
of real panel responses to test against.

Similarly, `syncXtream` treats VOD as optional: plenty of accounts are live-TV only, and a 404
on `get_vod_streams` must never cost the user their channel list.

## Several servers for one login

Some providers name more than one server for the same login, in case one is down. Added once per server, that
login brings everything twice: every channel, every film, and a guide that is downloaded from each. So it is
one provider. `Source.url` is its first server, `Source.otherUrls` has the rest.

**What is stored always has the address of the first server in it, whichever is in use.** A channel, a film and
a booked recording are known by their address, and favourites and watch history hang on them. If that
address followed the server in use, every change of server would be a new catalogue. So only what
goes out is sent to the one in use: requests by `ProviderServers.inUse`, streams by `ProviderServers.at`.

**The server in use stays until it fails,** even if another is faster, and even after the first one is back. When
something goes wrong, `ProviderServers.goOn` asks it for the account again, and the others 1.5 seconds later.
The first that takes the login is used from there on. A channel that is off the air looks like a server that
is gone, which is why a server that still answers isn't left, and why they are asked at most every ten seconds.

Who asks depends on who would notice:

- Requests in `XtreamApi` are repeated at the next server as long as nothing of the answer has been used yet.
- The player asks as soon as something fails to load, often with some seconds still to play, or when nothing has
  come for four seconds (`lookElsewhere`). It also asks before it shows an error, in case only this server is to
  blame for it (`triesElsewhere`). A channel whose connection is merely ended, as some are every half minute,
  reconnects without asking anybody.
- Nobody watches a recording, a download or what another app plays. There the server is made sure of first.

Which server is in use is remembered on the device and isn't part of a backup.

## One APK, two surfaces

Android TV, Fire TV, a phone and a tablet all run the same build. The device usually says
which it is — `UI_MODE_TYPE_TELEVISION`, the leanback feature — but not reliably: a Google TV
stick that reports a phone profile is a real thing, and so is a phone on a wall-mounted screen.
Guessing wrong is expensive, because the two surfaces want opposite things.

So the app asks, once, and remembers the answer: `AppSettings.AppMode`. Until it is answered,
the device's own opinion stands. The mode is asked on the first-run screen and changeable in
Settings → Display & playback, and the layout follows the mode, not the hardware.

On a television nothing plays on unseen. In standby, with another app in front, and after Home unless that
leaves a small window, a channel, a film and Multiview stop and let go of the provider's connection. They start
again when the viewer comes back: a television that keeps talking to an empty room is not a television.
A channel that is paused or behind live keeps its place, for as long as live pause reaches back.
Nothing begins unseen either. The app goes on putting up pages while it is away, for a recording that begins or a
reminder's channel, and those wait for the viewer. Only the fade from one page to the next stands still meanwhile. So
on the way back both are there for a moment, and the old one mustn't open its channel again beside the recording.
The film player's **Turn off** button stops a film for good and closes the app.

A phone goes on, as it may be in a pocket to be listened to. Only Multiview stops there too, and a
channel whose small window has been closed, because nothing is left to turn it off with.

For live channels this is `WhenOutOfSight`, and it goes by the activity: the page's own lifecycle also
stops when Back leads to the guide, which goes on with the same stream. It was written for televisions
early on and then lost in a merge, and up to 0.20.0 nobody noticed that channels talked on in standby
(#305). `OutOfSightTest` is there so that it can't happen again.

### A clickable row is not a focus target

The single most expensive bug in this app's history was not a crash but a row that could not be
reached.

`Modifier.clickable` gives a row its tap behaviour and its semantics. It does **not** make it
focusable. On a television, where a remote is the only input, that difference is the whole
interface: the d-pad walks the focus tree, and a row that is not in it does not exist. The
category rail, the transport bar, the channel column of the guide and every row of every menu
were all invisible to the arrow keys — the only thing OK could press was whatever happened to
hold the focus, which was play/pause. Users described the symptom as "the buttons don't work" and
"OK pauses the channel".

The rule that follows: anything meant to be pressed with a remote needs `focusable()` as well
as `clickable()`, and something has to ask for the focus when the screen opens, or the d-pad
has nothing to land on.

### And focusable() goes *after* clickable()

The order of the two modifiers is not a style question. Compose finds the key handler of a
focused element by walking the modifier chain and stopping at the **first focus target** — so a
chain of `focusable().clickable()` hides the clickable's own key handling, and pressing OK on
that element does nothing at all. The chain has to be `clickable().focusable()`.

The same walk explains why the up/down arrows did not walk a list of channels: Compose's 2-D
focus search gathers the *shallowest* focus targets in the tree, and on the home screen that is
the preview pane above the guide. The arrows walked the preview and stopped dead at the guide's
first row. So the rows are asked directly instead — see `VerticalListFocus`.

### And a button's chain must not change under it

A focus target is bound to the node it is attached to, and a node is bound to its place in the
modifier chain. So a chain that *changes* while the element holds the focus takes the focus with
it.

The transport bar drew a border around the focused chip by **adding** a `border` modifier when the
chip gained the focus and removing it when the chip lost it. Every chip that was there from the
start (guide, channels, pause, subtitles) kept working; every chip that arrived later — rewind,
forward, quality, all of them conditional on the guide catching up — was a picture to the arrows.
The same chip, walked past, in a bar where every other button could be reached.

The fix is to draw the border rather than add it: `border` is always in the chain, transparent
when the chip is not focused. The chain is then the same shape whatever the state, and the focus
target stays where it is.

The general rule: a row that holds the focus must not change its modifier chain. If a state has
to change something about the row, change the *values* of modifiers that are always there, not
the set of them.

## Hiding by language

`LanguageFilter` is applied where `CatalogRepository` hands out channels, movies and shows, driven by
`AppSettings.hiddenLanguages`. It is a query-time rule, not a stored flag: nothing is written to the
items, so a re-sync cannot undo it and switching a language back on is instant. With nothing hidden the
upstream list is returned untouched, and no title is looked at.

What is asked for a limited number of titles (search results, "Recently added") is filtered before it is cut to that
number: somebody who hides most of a library would otherwise get next to nothing. And a category with nothing
left in it is not listed. `observeEmptiedCategories` finds those by reading all names, once when a language is hidden
and again when a sync has settled. It remembers the answer: the guide needs it to know what to open on, so that a start
would otherwise wait for a scan of the whole library. What has changed since is found when the start is over. It also
remembers which names it went through (`namesMark`): Room reports every star and every film's page that was opened as a
change to the table, and those are no reason to go through all names again. Whatever stores a provider's list says so
with `AppSettings.namesStored`.

`LanguageDetector` answers only on positive evidence (a title or category tag, a language word in the
category name, or an unambiguous script) and otherwise returns null, which is never hidden. Tags that
are also countries or words (`AR`, `IN`, `IT:`) are not trusted, conflicting evidence gives null, and
shared scripts (Cyrillic, Arabic) are groups rather than guesses. Language names come from `Locale`;
`strings.xml` was rejected as a source because it holds the app's own UI text, not provider vocabulary.
It is deliberately separate from `ChannelNameNormalizer`, whose country-prefix rule feeds EPG matching.
The EPG matcher and what has been downloaded are not filtered. Favourites stay whatever their language, with one
exception: a channel is one line in the guide with all its copies, for other countries too, and a star goes to all of
them. Of those copies, the ones in a hidden language are left out (`LanguageFilter.favourites`), as they are from the
qualities to choose from and from what can be recorded or downloaded (`copiesOf`, `copiesFor`).

Search uses the detector the other way round: it says which language a film or show is in, so that somebody can pick
the right one of several copies.

## Dependency injection

`ServiceLocator` is a hand-rolled container. Hilt is the conventional choice and is
deliberately not used: it adds an annotation processor, a build-time graph and a class of error
message that is genuinely hard to read, in exchange for wiring about a dozen objects. For a
project hoping for drive-by contributions from people fixing their own bugs, "you can read the
whole graph in one file" is worth more than the ceremony.

## Testing

The parsers are pure functions over strings and streams, which makes them cheap to test
exhaustively — and they are where the bugs that ruin someone's evening actually live. Every
malformed case in `M3uParserTest` is something that should cost the user one channel, never the
whole playlist.

The Room migrations are covered the same way. `DatabaseMigrationTest` creates the oldest
schema the app ever shipped (version 2) with the data a user would miss if the upgrade wiped
it — a source, a favourite channel, a programme — migrates it all the way to the current
version, and checks both that the data survived and that the result matches the exported
schema exactly. A mistyped `ALTER TABLE` would otherwise be found on a user's device, where
the fix is `fallbackToDestructiveMigration`: the database rebuilt from nothing, with every
favourite and every recording gone. The test needs the exported schemas as assets, so they
are added to the **debug** variant only — the release APK has no reason to carry 460 KB of
schema history.

Things worth testing that are not yet covered, and would be very welcome contributions:

- `EpgRepository.sync` against a mid-stream failure, asserting the old guide survives
- `ChannelDao.replaceCatalogue` preserving favourites across a refresh
- `XtreamApi` against captured real-world panel responses (with credentials stripped)

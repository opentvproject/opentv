# The website

The pages at <https://opentvproject.com/> are the files in this folder. They are plain HTML with one
stylesheet and one small script. Nothing has to be built. When a change under `docs/` lands on `main`,
`.github/workflows/pages.yml` publishes it by itself.

| Page | File |
| --- | --- |
| Start | `index.html` |
| Features | `features/index.html` |
| Install | `install/index.html` |
| Help, questions and answers | `help/index.html` |
| Every setting, explained | `settings/index.html` |
| Privacy (the short version of [PRIVACY.md](PRIVACY.md)) | `privacy/index.html` |
| The short address for TVs, `opentvproject.com/apk` | `apk/index.html` |
| Page not found | `404.html` |
| Look, script, letters, pictures | `assets/` |

## Changing something

Edit the page, then look at it in a browser:

```bash
python3 -m http.server --directory docs
```

and let the helper check it. It finds broken links, missing pictures, titles that are too long, a page that is
missing in `sitemap.xml`, anything that would be loaded from another site, and settings that have another name in the
app by now:

```bash
python3 docs/site.py check
```

The top and the bottom are the same on every page. If you change them, change them everywhere; the check tells you if
one differs.

**After a release** nothing needs doing: the version number comes from GitHub, and the buttons always lead to the
newest APK. If the release brings something new, add it to `features/index.html` and, if it matters to many people, to
the guide on the start page. If a setting is new, gone, or starts out differently, change `settings/index.html`. If the
app contacts a new address, add it to `PRIVACY.md` and `privacy/index.html`.

**An entry on the settings page** is a `<details class="set">` like its neighbours: the name, how it is set on a new
installation, what it does, and rows such as "When it helps", "Where" and "Choices". Leave out a row that has nothing
to say. `id` is its address (`settings/#playback-buffer`), so don't change it. `data-s` is the name of its text in
`app/src/main/res/values/strings.xml`; with it the helper notices when the app calls the setting something else.
`data-w` holds more words to find it by, such as "freeze" for the buffer. The version the page describes stands near
the end of the page.

**Downloads and stars** on the start page are counted by `.github/workflows/pages.yml` whenever it publishes the pages,
and once a day by itself. No visitor's browser asks for them. The numbers in `index.html` are only shown if GitHub
doesn't answer that day. The downloads are those of the APK on GitHub. Whoever updates downloads again, so the page
says "updates included", and they are not to be called users. Reviews are only ever real ones from the two stores.

**Styles and scripts** get a new address with every change (`site.css?v=1a2b3c4d`), also from `pages.yml`: browsers keep
them for ten minutes, and would otherwise show a new page with old styles. In this folder they have none.

**Words people search for.** Titles and headings use what people really type into Google: IPTV player, Firestick
(hardly anybody writes Fire TV Stick), Downloader code, Xtream Codes, M3U, EPG, buffering. Keep them when you change a
heading. No names of TV companies or of other players, and nothing that sounds like free channels.

**Firesticks that can't run OpenTV** are listed in `install/index.html` under `#which`. Amazon keeps adding models with
its own system, Vega OS; <https://www.aftvnews.com/> keeps a list of them.

## What has to stay as it is

- `opentvproject.com/apk` is what people type on their TV. (The Downloader code 6398449 leads straight to the newest
  APK on GitHub.)
- GitHub sends the old address, `opentvproject.github.io/opentv/`, on to the new one, `/apk` included. That only works
  as long as the new address stays set in the project under Settings → Pages.
- `docs/PRIVACY.md` is the address both app stores have for the privacy policy.
- The site loads nothing from other places: no fonts, scripts, statistics or pictures. The only thing it asks for is
  the newest version, from `api.github.com`.
- The buttons for Google Play and the APK work without JavaScript.

## Pictures

Every picture shows the real app with made-up channels, programmes and films. The artwork in them was drawn for this
project. **Never use a picture with a real channel's logo, a film poster or a still from a programme**: they belong to
somebody else. The same goes for store badges and other companies' logos. Name other products in plain text, and only
to say what OpenTV works with.

TV pictures are 1600 × 900 (and 960 wide for small screens), phone pictures 720 wide (and 360), laptop pictures
1600 × 1000 (and 960), all as WebP. The same views are in `docs/screenshots/` as PNG for the README.

`ph-setup`, `ph-code`, `ph-add`, `ph-channels`, `lap-channels` and `lap-cats` show the two pages that the TV serves to a
phone or laptop: `pairing/PairingPage.kt` and `pairing/ManagerPage.kt` in the app. When one of them changes, take its
pictures again, with made-up channels, an address such as `http://tv.example.com:8080` and no network numbers.
`tv-setup` and `tv-manage` are the TV's side of it. Take them on the Android simulator: the address in them,
`10.0.2.15`, is the same on every simulator and nobody's home.

The letters are Barlow, under the SIL Open Font License (`assets/fonts/OFL.txt`).

## Another address or another name

```bash
python3 docs/site.py address https://new.example/
```

changes the address in every page, `sitemap.xml` and `robots.txt`. Then set the new address in the project on GitHub
under Settings → Pages → Custom domain, and change it here too:

- `README.md` and the "Website" field of the project on GitHub
- Google Play and the App Store, if they link to the site

GitHub sends visitors of the old address on to the new one.

For the address to lead here, its DNS needs these entries, made with the company it was bought from:

| Type | Host | Value |
| --- | --- | --- |
| A | `@` | `185.199.108.153`, `185.199.109.153`, `185.199.110.153`, `185.199.111.153` (four entries) |
| CNAME | `www` | `opentvproject.github.io.` |

```bash
python3 docs/site.py name "New Name"
```

gives the app another name on every page. The pictures show the name inside the app, so they have to be taken again
once the app itself has changed.

Somebody else's copy of this project needs no changes: on `somebody.github.io/their-copy/` the buttons lead to the
releases of that copy.

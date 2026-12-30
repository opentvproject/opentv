# Releasing

Releases are cut by pushing a tag. GitHub Actions does the rest.

```bash
git tag v0.1.0
git push origin v0.1.0
```

`.github/workflows/release.yml` runs the tests, assembles the release APK and attaches it to a
GitHub release.

## Signing

**Right now, release builds are signed with the Android debug key.** This is deliberate, and
it is temporary.

An *unsigned* APK cannot be installed on Android at all — the installer rejects it before the
user sees anything, with an error that explains nothing. That would mean no one can test the
app until signing infrastructure exists. So `app/build.gradle.kts` falls back to the debug key
when no keystore is configured, and the result installs fine.

The cost, stated plainly: **when the project moves to a real keystore, Android will refuse to
upgrade over a debug-signed install.** Everyone testing today will have to uninstall and
reinstall, losing their settings. That is fine for a handful of early testers and completely
unacceptable once there are hundreds. **Set up real signing before announcing the project
publicly.**

### Setting up real signing

1. Generate a keystore:

   ```bash
   keytool -genkeypair -v -keystore upload.jks -keyalg RSA -keysize 4096 \
     -validity 10000 -alias opentv
   ```

2. Add these repository secrets under **Settings → Secrets and variables → Actions**:
   `KEYSTORE_BASE64` (the output of `base64 -i upload.jks`), `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
   `KEY_PASSWORD`.

3. That is all — `release.yml` and `build.gradle.kts` already pick them up. The release notes
   will report `signed: yes` instead of `debug-key`.

**The keystore must belong to the project, not to one person.** A single maintainer holding
the only copy is the same single point of failure this project exists to avoid — if they go
quiet, nobody can ship an upgrade, and every user is stranded on whatever version they have.
Share it among at least two maintainers, and back it up somewhere that is not one laptop.

Losing the keystore is unrecoverable. There is no reset.

## The app's ids at Trakt and OpenSubtitles.com

Both services know the app by an id of its own. The release workflow puts them into the build; a
build without one has no sign of that feature, and neither has a copy built by somebody else.

- **Trakt**: register the app at <https://app.trakt.tv/settings/apps/api/new> with the redirect URI
  `urn:ietf:wg:oauth:2.0:oob`, and store its *Client ID* as the repository **variable**
  `TRAKT_CLIENT_ID`. It isn't a secret, and the client secret isn't needed.
- **OpenSubtitles.com**: make a consumer for the app at
  <https://www.opensubtitles.com/en/consumers> and store its key as the repository **secret**
  `OPENSUBTITLES_API_KEY`. One key serves everybody. An app that asks its users to bring a key
  of their own is shut out there.

Both belong to an account, so like the keystore they should not hang on one person alone.

## Version numbers

Bump `versionCode` and `versionName` in `app/build.gradle.kts`. `versionCode` must increase on
every release; Android uses it, not `versionName`, to decide what counts as an upgrade.

## Important versions

People can switch off being told about new versions (Settings → About → *Tell me about new versions*). The versions that
everybody should have are announced all the same. There are two ways to make a version one of those, both in its part of
`CHANGELOG.md`:

- a `### Security` heading, for a version that closes a security hole;
- a line of its own with `<!-- important -->`, for anything else that can't wait.

`release.yml` then puts a line such as `<!-- important since 0.19.2 -->` at the end of the notes of that release and of
every later one, so it also reaches people who have missed several versions. GitHub doesn't show it. If it turns out only
afterwards that a version was important, add that line to the notes of the newest release by hand. Use this sparingly:
somebody who has switched the news off doesn't want to see it.

## Reading a note about a crash

If OpenTV closes unexpectedly it makes a note, and whoever has it can send it as a bug report. The classes and
functions in it go by their real names, but the line numbers are those of R8, which makes the app small. The list
that translates them back belongs to that one build. The release workflow keeps it for 90 days, as the artifact
`opentv-mapping-v0.18.0` of its run. With it and `retrace` from Android's command-line tools:

```bash
retrace mapping.txt note.txt
```

A report sent from a television tells the places in a shorter form, so that they fit into a QR code:

```bash
retrace --regex '%c\.%m:%l' mapping.txt note.txt
```

After the 90 days, build the tag again: `./gradlew assembleGithubRelease` leaves the list in
`app/build/outputs/mapping/githubRelease/`. It is the same one if its `pg_map_id` is that of the APK, which
`strings classes.dex | grep pg-map-id` shows.

# Testing OpenTV on Windows

OpenTV is an Android app, not a native Windows app. On a Windows PC you test it in an Android TV
emulator. The emulator runs the debug build, so you don't need a release build or a physical TV.
This page is the Windows counterpart of [TESTING.md](TESTING.md), which has the checklist (A–G),
the log lines worth reading and how to report a bug. Everything here is PowerShell.

## One-time setup

Follow [Setting up in CONTRIBUTING.md](../CONTRIBUTING.md#setting-up) for JDK 17+ and cloning. The
build compiles against Android SDK platform 36 (`compileSdk` in `app/build.gradle.kts`), which
Gradle downloads if the licences are accepted. Android Studio users can skip the command line
below: Device Manager creates the same virtual TV from the same system image.

Otherwise install the Android SDK command-line tools, set `ANDROID_HOME` to the SDK directory and
accept the SDK licences. `ANDROID_HOME` is a user environment variable, so it only appears in
terminals opened after you set it:

```powershell
[Environment]::SetEnvironmentVariable("ANDROID_HOME", "<path to your SDK>", "User")
```

Open a new terminal, then install the emulator and an Android TV image and create a virtual TV
(pick another name if `OpenTV_TV` exists). The Android CLI takes `/`-separated package
identifiers; `avdmanager` takes `;`-separated ones:

```powershell
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\android.exe" sdk install "emulator"
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\android.exe" sdk install "system-images/android-36/android-tv/x86_64"
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\avdmanager.bat" create avd -n OpenTV_TV -k "system-images;android-36;android-tv;x86_64" -d tv_1080p
```

**Turn the keyboard on.** A new TV AVD may have `hw.keyboard=no`, in which case your PC keyboard
and the extended-controls D-pad do nothing. Close the emulator and set `hw.keyboard=yes` in
`%USERPROFILE%\.android\avd\OpenTV_TV.avd\config.ini` (keep a copy of the file first).

The emulator needs hardware virtualisation. If it won't start, or runs painfully slowly, turn on
virtualisation in the BIOS, enable the Windows Hypervisor Platform feature, and check with
`& "$env:ANDROID_HOME\emulator\emulator.exe" -accel-check`. Virtual devices live under
`%USERPROFILE%\.android\avd` and can take several GB.

## Daily loop

Always use the SDK's `adb`. An older `adb` elsewhere on PATH (for example in `C:\Windows`) reports
a server version mismatch, or keeps killing the SDK's adb server, and the emulator never shows up.

```powershell
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
Start-Process "$env:ANDROID_HOME\emulator\emulator.exe" -ArgumentList "-avd OpenTV_TV"
for ($i = 0; $i -lt 60; $i++) {
    if ((& $adb shell getprop sys.boot_completed 2>$null).Trim() -eq "1") { break }
    Start-Sleep -Seconds 5
}
& $adb devices
```

From the repository root, rebuild, install and launch after each change. The `&&` chain stops at
the first failure, so nothing is installed from a broken build:

```powershell
.\gradlew.bat :app:assembleGithubDebug && & $adb install -r "app\build\outputs\apk\github\debug\app-github-debug.apk" && & $adb shell am start -n app.opentv.debug/app.opentv.MainActivity
```

The debug app is `app.opentv.debug`, with its own data; `install -r` keeps that data. If more than
one device is connected, set `$env:ANDROID_SERIAL` to the emulator's serial from `adb devices`.
To check that what is installed is what you just built, compare the APK's hash with
`Get-FileHash` before and after installing.

This loop tests the debug build only. Release builds are signed differently (see
[RELEASING.md](RELEASING.md#signing)), so it says nothing about signing or upgrading over a release.

Quit the emulator from its own window, or with `& $adb emu kill`, not by ending the process, so the
virtual disk is flushed cleanly.

## Driving the app

- **The TV profile has no touchscreen.** Clicking the emulated screen does nothing useful. Use the
  keyboard arrows, Enter and Escape, or the extended controls' D-pad. Focus can be subtle on the
  setup screen: press a direction to move focus before you select.
- **Scripted key presses:** `& $adb shell input keyevent KEYCODE_DPAD_DOWN` (and `_CENTER`,
  `_RIGHT`, `KEYCODE_BACK`). The player's overlay hides within seconds, so send a whole sequence
  in one command rather than one call at a time.
- **A black screen after leaving the player** means the app is alive but not drawing. Force-stop
  and relaunch (`& $adb shell am force-stop app.opentv.debug`, then the launch line). If it
  happens on a real device too, that is a bug: report it.
- **If input or the emulator misbehaves**, close it and cold-boot without loading or saving a
  snapshot. You need both flags; `-no-snapshot-save` alone still loads an existing snapshot.

  ```powershell
  Start-Process "$env:ANDROID_HOME\emulator\emulator.exe" -ArgumentList "-avd OpenTV_TV -no-snapshot-load -no-snapshot-save"
  ```

  This keeps app data. Avoid `-wipe-data` unless you mean to erase the virtual device.
- After a cold boot or a crash, open Settings → Providers. If the app shows the first-run "How will
  you use OpenTV?" screen, the provider isn't in this device's data. Add it again before the
  checklist means anything.

## Things that look like bugs but aren't

- **"The server rejected these credentials" (HTTP 401) when the password is right.** Many accounts
  allow one connection. Playing within a minute or two of launching the app, or zapping channels
  quickly, leaves the previous connection open and the provider refuses the next. Wait, and if you
  need to be sure, compare `active_cons` with `max_connections` in the provider's account
  response, printing only those two fields. Some individual channels also refuse on their own.
- **The catalogue doesn't refresh when you expect.** It syncs on the first launch after an install
  and on the 6-hour schedule. Forcing the job from adb doesn't help. Use a refresh button in
  Settings → Display & playback → Content instead.
- **Emulator timings aren't device timings.** Network, CPU and storage differ from a real TV, and a
  slow guide download that times out here may be fine on hardware. Use the emulator to compare two
  builds, not to quote a number.

## Comparing against a baseline

To tell whether a change caused something, install a build without it on the same data and note
the numbers (channel count, `Matcher: N of M`, sync time). Make a second working copy of the commit
before your change with `git worktree add ..\opentv-baseline <commit>`, build it there, and
`install -r` it over your build. Both use the same package, so the provider and settings carry
over. A new worktree doesn't get your untracked `local.properties`; copy it across if the build
can't find the SDK. Repeat each measurement a few times: one sync run is not a result. Remove the
worktree when you're done with `git worktree remove ..\opentv-baseline`.

## Setting up state quickly (advanced)

The debug build is debuggable, so you can edit its settings from the PC instead of clicking
through screens, for example to put the app into a state with many categories switched off. The
file's format is internal and can change between versions, so treat this as a shortcut, not an API:

```powershell
& $adb shell am force-stop app.opentv.debug
& $adb shell run-as app.opentv.debug cat shared_prefs/opentv_settings.xml    # read it
```

Edit a copy, push it back (`adb push` to a temp path, then `run-as ... cp` over the original) and
relaunch. Note the original first so you can put it back. The settings file holds your provider's
details in places, so don't paste it into an issue.

## Automated tests

Run these before any device check. They need no emulator:

```powershell
.\gradlew.bat :app:testGithubDebugUnitTest
```

That is one of the app's four variants, and what [CONTRIBUTING.md](../CONTRIBUTING.md#pull-requests)
asks you to run before pushing. GitHub tests all four, each on a machine of its own. To do the same
here, run them one after another: `testGithubReleaseUnitTest`, `testPlayDebugUnitTest` and
`testPlayReleaseUnitTest`. All at once with `.\gradlew.bat test` needs more memory for the compiler
than the project allows it (`kotlin.daemon.jvmargs` in `gradle.properties`).

## Which checks the emulator can answer

Of the checklist in [TESTING.md](TESTING.md): A, B, C, E and F work well here, since they depend on
your provider's data, not the hardware. D (playback) and G (fast switching) depend on the device
and the stream, so treat an emulator pass as a hint and confirm on a real TV or phone when you can.
The "Recent feature checks" table applies too; say in your report that you used the emulator.

## Before you open a PR

- The unit tests pass.
- For a change to the interface, you ran the relevant checks above on the emulator.
- Nothing in the description, screenshots or pasted logs contains your provider's URL, username or
  password.
- It is one change, with the *why* in the description ([CONTRIBUTING.md](../CONTRIBUTING.md#pull-requests)).

If a test run seems to do nothing, it passed: Gradle prints failures, not successes. The reports
are under `app\build\test-results\`.

## Logs

`& $adb logcat` shows everything; filter by the tag in the line you care about, for example
`& $adb logcat -s CatalogRepository`.

The quick loop in [TESTING.md](TESTING.md) is a bash script, so on Windows do its steps by hand:
the rebuild-install-launch line in the daily loop, then the checklist, then save the log for the
report. Clear the log before you start so it only holds your run:

```powershell
& $adb logcat -c                          # before the run
& $adb logcat -d > testrun.log            # after it: dump what was recorded
```

Review `testrun.log` for credentials before you attach it. For a bug report use the tags CONTRIBUTING asks for:
`& $adb logcat -s OpenTV:* EpgRepository:* SyncWorker:*`. Logs and the settings file can contain
URLs and account details, so review and remove credentials before you share any, and follow
[Reporting in TESTING.md](TESTING.md#reporting) (device, Android version, OpenTV version, source
type; for the emulator, say "Android TV emulator, API 36").

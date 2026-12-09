# Testing OpenTV on Windows

OpenTV is an Android app, not a native Windows app. On a Windows PC you test it in an Android TV
emulator. The emulator runs the debug build, so you don't need a release build or a physical TV.
This page is the Windows counterpart of [TESTING.md](TESTING.md), which has the checklist (A–G),
the log lines worth reading and how to report a bug. Everything here is PowerShell.

## One-time setup

Install JDK 17 and the Android SDK command-line tools, then set `ANDROID_HOME` to the SDK
directory and accept the SDK licences. `ANDROID_HOME` is a user environment variable, so it only
appears in terminals opened after you set it:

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

Quit the emulator from its own window, or with `& $adb emu kill`, not by ending the process, so the
virtual disk is flushed cleanly.

## Driving the app

- **The TV profile has no touchscreen.** Clicking the emulated screen does nothing useful. Use the
  keyboard arrows, Enter and Escape, or the extended controls' D-pad. Focus can be subtle on the
  setup screen: press a direction to move focus before you select.
- **Scripted key presses:** `& $adb shell input keyevent KEYCODE_DPAD_DOWN` (and `_CENTER`,
  `_RIGHT`, `KEYCODE_BACK`). The player's overlay hides within seconds, so send a whole sequence
  in one command rather than one call at a time.
- **Back from the player can leave a black screen.** The app is still alive but not drawing.
  Force-stop it and relaunch: `& $adb shell am force-stop app.opentv.debug`, then the launch line.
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
  need to be sure, read `active_cons` against `max_connections` from the provider's account
  response. Print only those two fields. Some individual channels also refuse on their own.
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
over. Repeat each measurement a few times: one sync run is not a result. Remove the worktree when
you're done with `git worktree remove ..\opentv-baseline`.

## Setting up state quickly

The debug build is debuggable, so you can edit its settings from the PC instead of clicking
through screens, for example to put the app into a state with many categories switched off:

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
.\gradlew.bat :app:testGithubDebugUnitTest      # one variant, the quick check
.\gradlew.bat test                              # all four variants, as CI runs them
```

If a test run seems to do nothing, it passed: Gradle prints failures, not successes. The reports
are under `app\build\test-results\`.

## Logs

`& $adb logcat` shows everything; filter by the tag in the line you care about, for example
`& $adb logcat -s CatalogRepository`. Logs may contain URLs and account details, so review and
remove credentials before you share any.

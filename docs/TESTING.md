# Testing OpenTV

There is no QA department; there is you, your provider and your telly. This page makes that
count. The app logs everything it does, so a bug report with a log attached is usually a fix
within the day — and a "works for me" without one is usually nothing.

On Windows, or with no device handy, see [TESTING-WINDOWS.md](TESTING-WINDOWS.md) for the emulator setup.

## The quick loop (with a Mac/PC on the same network)

```bash
bash test-run.sh        # reinstalls, launches, records to testrun.log, shows a checklist
```

## What to test after any change

| # | Check | Pass looks like |
|---|-------|-----------------|
| A | Quality grouping | One row per logical channel; "N qualities" badge on grouped ones |
| B | Guide feeds | Gear → enable a guide for your country → "matched N of M" reported |
| C | Now/Next | Matched channels show programme + progress bar, not "No guide information" |
| D | Playback | Channel plays; quality switch top-right; switching mid-stream keeps playing |
| E | **Wrong matches** | No channel shows another channel's programmes — the worst bug this app can have. Report the exact channel name |
| F | State survives | Favourites/hidden survive a refresh and an app restart |
| G | Fast switching | Holding channel-change never wedges playback (one tune when you stop) |

## Recent feature checks

Run the automated unit tests before device checks:

```bash
./gradlew :app:testGithubDebugUnitTest
```

| Area | Check | Pass looks like |
|---|---|---|
| Hide by prefix | Channel manager → Hide by prefix: tick a tag (or Select all, then untick some), Review, Apply; reopen the picker | Counts and sample names match the channel list, the review lists exactly what is hidden, categories left with no visible channels switch off, the ticked tag no longer appears afterwards, and "Undo last filter" (offered after applying and when the picker reopens) restores exactly that run and nothing older. Pressing Done with tags ticked asks before discarding. On the review, with a d-pad: each tag shows its first 25 channels; Down from the buttons enters the list, Up/Down scroll a page, Right shows every channel of the tag pinned at the top, Left folds it back (or, if already folded, returns to the buttons). Check the phone layout too: the header buttons wrap under the title |
| Hide from guide | Hold OK (or Menu) on a channel → Hide channel, in grid and list layouts; try a plain channel, a favourite and one being recorded | Plain channel hides at once; favourite and recording channels ask first (Cancel is the default and changes nothing). Focus moves to the row above (or the row below when the first row is hidden), and the message names the channel, its category and the row now in focus. The channel shows as hidden in Settings → Channels, and stays hidden after a restart and a refresh |
| Category settings | Hide/reorder Live TV, Movies and Shows categories, including with multiple providers; leave and reopen settings | Visibility and order persist, source-specific categories stay separate, and hidden entries remain manageable |
| Movies/Shows navigation | Switch provider, All, and individual categories from the left rail | The selected category grid belongs to the selected provider; returning to All restores home shelves |
| My Views | Play a movie/episode, change profiles, use only the remote to focus and clear one card, clear a show, then clear all | Remove buttons have a clear d-pad focus state; history is profile-specific; >95% is Watched; clearing a show removes its episode entries; clearing all is confirmed |
| Next episode | Play an episode with a following episode, then one at the end of a series | Prompt appears in the final minute only when a next episode exists; Play Next advances immediately; Dismiss prevents auto-advance |
| Next episode, left part-way before | Leave S1E2 in the middle, then play S1E1 to its end, once without touching the remote and once pressing a key at the question | The question where to start counts down from 10 seconds and then resumes by itself; any key or touch stops the countdown and it waits for an answer; opened from the show's page it never counts |
| Continue watching a show | Watch S1E1 of two shows to the end, then the last episode of one of them; look at Shows and at My Views, with a remote and on a phone; open the card, leave the player once its buttons have gone; tick an episode of a third show; switch the provider off and on | Each show has one card, with its name, the next episode and no bar, the one watched last first; the card starts that episode from its beginning; the highlight is back on the card, wherever that has gone; a show whose last episode was watched has no card, nor has one that was only ticked; nothing of a provider that is switched off is there |
| Channels with a remote | In the grid and in the simple list: press ☰ on a channel and go through its menu; hold OK on a channel and let go; add an M3U list without channel numbers; switch on "Jump from the last channel to the first", press Up on the first channel, hold Down near the end, press Right and then Up; watch a channel, open the channel list with Left and do the same there, once more after changing the channel | The menu's first entry is highlighted, and letting go of OK starts nothing; the channels are counted from 1, and typing such a number while watching leads there; the highlight goes to the other end of the list, a held key stops there; Right and then Up leads to the buttons above the guide; in the player's list, the channel you watched before ("Last") is reached with Up from the first one |
| Page keys | With a remote that has them: page down and page up in the guide and in the categories, each followed by an arrow key | The highlight goes along, and the arrow key moves on from there |
| Search | With a large guide: search for a word from a programme's title, then for one that only a description has; type on while it is searching | Titles are there almost at once, descriptions follow below them, channels, films and shows as well; nothing is left over from the word before |
| Last channel | Watch a channel from a later category, close the app and open it again. Move the highlight to a radio station and press "Watch" on the small picture. In full screen change the channel, open Multiview and press Back | The guide opens on that category with the channel highlighted; "Watch" opens what the picture shows; Back leads to the channel that was on last |
| Casting | On a phone, cast a channel, go back and open a film, then one that you have started before; leave the film's page and open it again; play a recording; stop casting | Each film goes to the TV by itself, the started one after the question where to go on, and the channel stays on until then; opened again it plays on undisturbed; the recording plays on the phone; after stopping, the film goes on here from where it was |
| Reminders and the PIN | Set a PIN, hide a category behind it, and lock a channel that is there twice. Then reminders for a hidden, a locked and an ordinary channel: press "Switch", and tap the notification, while a channel is on, while a film is on and with the app closed. Watch a hidden channel, close the app and open it again | The hidden and the locked channel ask for the PIN every time, and both copies are locked. The new channel has its picture and sound, and Back leads to where you were, to the film too. After the restart the guide's small picture shows nothing from the hidden category |
| Watched episodes | Play an episode to its end, tick another with the button on its row; with a remote and on a narrow phone, with a show of a provider and one of an add-on | Watched rows are dimmed, say "Watched" and have a filled tick, the others an empty circle; the season's heading counts them ("2/8") and says "Watched" when all are; a downloaded one says so in the Library too |
| Remote buttons | Settings → Live TV & reminders → Remote buttons: set Left to Rewind and Right to Forward, play a channel full screen with "Pause & rewind live TV" on, press each several times, then open the bar; reset afterwards | Each press skips without opening the bar, and a "behind live" line shows for about five seconds; with the bar open Left/Right move along it and every button on it can be reached; the channel list opens from the bar; reset brings back the channel list on Left and quality on Right |
| Guide switched off | Settings → TV guide: with a free guide on and downloaded, switch it off, look at a channel that used it in the guide, Search and Sports, then switch it back on | Its programmes disappear without a restart, or the channel goes by another guide that has it; back on, they return without a download if the guide was updated within the refresh interval |
| Guide updates | Settings → TV guide, with the remote: press Update on a large guide, then on a second one, then Cancel on the first; press Update all, leave the page and come back; also with the network off | The remote stays on the button as it turns into Cancel and back. The first guide shows a percentage or the programmes so far, the second says "Waiting for other downloads" and starts when the first is cancelled. The update is still going on return. Without a network each row says "Update failed", why, and when it last worked |
| Live player on a TV | Play a channel, press OK and go along the whole bar and back with the remote; again with "Pause & rewind live TV" on, in a language with long words, and with everything set larger | The buttons are as big as those under a film. The one with the remote on it says its name, the others have theirs as far as there is room; a button is never cut off while the remote is on it |
| Live player by touch | On a phone, play a channel full screen: open the channel list with Channels on the control bar, tap the picture beside it, open it again and tap a channel; then swipe slowly along the control bar for more than five seconds and let go | A tap beside the list closes it without bringing up the bar, and a tap on a channel plays it; names stay clear of the camera cutout; the bar stays up during the swipe, hides about five seconds after it, and reopens at its start |
| Seeking | Drag the VOD timeline and use d-pad left/right/down while it has focus | Drag seeks to the selected position; d-pad directions move focus off the timeline to the transport buttons (Rewind/Forward seek in 15s steps) |
| External subtitles | Choose SRT, VTT, SSA/ASS or TTML for a movie and an episode | Subtitle loads and playback resumes near the current position; unsupported formats show a message; a device without a file-picker app does not crash |
| Display | Change language, size and color palette; test both Light and Dark | Language reloads correctly; size applies across screens; each palette remains readable in both modes and preferences survive restart |
| Right to left | Choose Arabic, as on a TV: with the remote from a channel to its programmes and back, to the categories and the side menu, through Sports, the channel manager and the tiles of Multiview. Then choose Vietnamese and open the categories from the guide | In Arabic the screen is the mirror image, and so is the way of the remote: the categories are on the right, the programmes on the left. Multiview is as in the other languages, with all its pictures on the screen. The categories open in both languages |
| Memory | Toggle live preview off, visit Movies/Shows, then navigate away and back | No preview stream runs while disabled; category grids remain responsive; feeds repopulate when returning |

## The automated suite

```bash
./gradlew :app:testGithubDebugUnitTest    # parsers, matching, repositories, screens, the Room migrations
```

Everything runs on the JVM — no device, no emulator. The Room migrations are tested against
the exported schemas, so a migration that does not produce exactly what Room expects fails
here rather than on a user's phone. **If you add a migration:** bump the version, add it to
the chain in `DatabaseMigrationTest`, and re-export the schema (the build does it).

## Reading the log

Interesting lines and what they mean:

- `Matcher: N of M channels have a working guide` — the headline EPG number.
- `Feed 'X' failed: <reason>` — a guide source failed; the same text shows in Guide settings.
- `Source N: ... channels` — catalogue sync result.
- `AndroidRuntime: FATAL` — a crash; everything above it in the log is the story.

## Reporting

Open a GitHub issue with: device + Android version, what you did (checklist letter is
enough), what happened, and the relevant chunk of `testrun.log`. **Strip your provider's
URL/username/password first** — logs deliberately never print credentials, but check what
you paste anyway.

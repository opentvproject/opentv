# Changelog

## 0.21.0

### New

- **Arrange Multiview the way you like.** Two channels can stand side by side or one above the other, share the screen
  60/40 or 70/30, or one is a small picture on top of the other, in two sizes and wherever you want it. With a remote,
  Menu shows the layouts. Hold OK to make a picture the main one, or an arrow to enlarge it, change its channel or add
  another. On a phone or tablet, drag the small picture with your finger. The sound can stay with one channel while you
  look around, and the channel keys change the picture you are on. Contributed by @KingHavok. (#187, #189, #205, #210)
- **Choose what Menu does while you watch a channel, and what happens when you hold a button:** Settings → Live TV &
  reminders → Remote buttons. Until now, only short presses of the arrows could be changed. Contributed by @KingHavok.
  (#191)
- **Put the buttons over a live channel in your own order, and hide those you don't need:** Settings → Live TV &
  reminders → Live TV toolbar. Contributed by @KingHavok. (#201)
- **Choose what the guide looks like:** Settings → Display & playback → Guide appearance. Show two, three or four hours
  at once and a line for the time from top to bottom. Give the titles and the channels' names a second line. Switch off
  the logos or the colour of what's on now, or make the highlight easier to see. Contributed by @KingHavok. (#194, #203)
- **Channels from a TV tuner, for you to try.** If your television or box gets channels from an aerial, cable or dish by
  itself, OpenTV can show them in Live TV next to your provider's, with their guide: Settings → TV tuner. A USB tuner
  works if Android knows it, often through its maker's app. OpenTV has no drivers of its own. So far it's for DVB only,
  and nobody has tried it with a USB tuner yet. If you have one, please tell us how it goes. Contributed by @KingHavok.
  (#223)
- **If your provider gave you several servers for the same login, enter them all.** They go into the field for the
  server address, one after the other. OpenTV uses one of them and goes on with another when it stops answering, also in
  the middle of a channel, a film or a recording. It's still one provider, with one list and one guide, so nothing has
  to be downloaded twice. For a login you already have, add them under Settings → Providers → Edit. Suggested by
  @buffinit. (#303)
- **Episodes show a picture and what they are about,** if your provider or add-on sends that along. Suggested by
  @buffinit. (#304)

### Fixed

- **On a TV, a channel no longer plays on unseen after Home or in standby.** Its sound went on, and nothing was left on
  screen to stop it. Now the channel stops at once and is on again when you come back. A paused one keeps its place, and
  a recording or a reminder's channel that comes up meanwhile waits for you. Closing the small window stops the channel
  on every device. Reported by @nasifmuhammed2000-bot, and tried on a Fire TV Stick by @usr20210909. @eugeneogongo worked
  out a repair, too. (#305, #307)
- **The guide stays on the category you chose a channel from,** and opens there the next time. When a channel kept
  stalling and OpenTV went on with another copy of it, the guide moved to that copy's category, often the very first one.
  Reported by @jfitie. (#306)
- **Updating from inside the app works on Android 6, too,** from this version on. There it always failed once the new
  version was downloaded, so this one still has to be installed by hand. Reported by @d3nhatv0lam. (#301)
- **The guide no longer shows another channel's programmes for a moment** when you change to a group that has a channel of
  the same name. Contributed by @KingHavok. (#283)
- **An automatic update waits while you are pressing buttons** and the guide still has enough to show, so that the two
  don't get in each other's way on a slow device. Contributed by @KingHavok. (#293)
- **Less work for your device.** The guide scrolls and is read with less effort, OpenTV opens without getting Films and
  Shows ready first, and channels start and play without what only films and Stats need. Contributed by @KingHavok.
  (#285, #287, #289, #290, #295, #297, #299)
- **The picture has its new shape as soon as you choose one.** After Fill or Stretch it used to keep its old size until
  the buttons over it were gone.
- **What the guide shows is where its time is.** A very short programme is drawn wider than it lasts so that you can
  read its name, and everything after it used to slide to the right, away from the times above.
- **The highlighted programme in the guide is easier to read.** The highlight used to lie over its title like a veil. The
  same goes for a channel's menu and the menus in Multiview.
- **The guide no longer closes the app when a programme is said to go on for weeks,** and no longer jumps back when you come
  to a channel whose guide is shorter than the others'.
- **Settings → Manage on phone or laptop shows its address on a phone held upright, too.** Only the code could be seen
  there.
- **An enlarged picture in Multiview always fills the screen.** On some devices it stayed small, in a corner. And while one
  is enlarged, OpenTV no longer says that your device can't keep up.
- **Multiview with a remote:** the list of channels starts with a highlight, Down leads from the name to Save, and saved
  ones can be opened when no channel is on yet.
- **HD channels that stutter or flicker although nothing seems to be wrong.** Some broadcasters say only of every second
  or third picture when it is due, and leave the others to the player. OpenTV showed those at the wrong moment, and no
  other decoder could help. Now it works out when they are due. If a channel still stutters on your device, please send
  us a photo of Stats. Reported by @SileC. (#156)

## 0.20.0

### Security

- **A backup without logins no longer gives them away through a playlist.** If one of your playlists is a file on the
  device, or comes from an address that doesn't show a login, such a backup had a copy of its channels, and their
  addresses can have your provider's user name and password in them. Please treat a backup of that kind that was made
  with 0.15.5 to 0.19.2 as one with logins, and don't pass it on. After restoring a new one, choose the file again under
  Settings → Providers.

### New

- **Hide channels, films and shows by language.** Settings → Categories → Hide by language lists the languages found in
  your library, with how much there is in each. Switch one off, and what is in that language is gone from the lists, the
  rows of films and shows, Search, Radio and Sports, also when your provider adds more of it later. Nor is it offered as
  another quality of a channel. OpenTV goes by what your provider writes, such as `EN -`, `[FR]` or the name of a
  category, and by scripts such as Korean or Thai. What can't be told is always kept, and so are your favourites.
  Contributed by @elsimer-flvs. (#253)
- **Search says in which language a film or show is, and lets you choose one.** Handy when a provider has the same film
  once in every language. Suggested by @jfitie. (#255)
- **Choose a playlist that is on your device instead of typing where it is.** The new folder button next to Paste shows
  the playlists in OpenTV's own folder, and opens your device's file picker for all others. A refresh reads the file
  again, so changes in it arrive. Where the file picker doesn't allow that, OpenTV keeps a copy. Suggested by
  @usr20210909. (#254)

### Fixed

- **Back from a film takes you to the search as you left it,** with what you typed, what was found, and the film you
  opened highlighted. You used to have to type it all again. Reported by @jfitie. (#255)
- **The guide keeps up with the remote.** A quick second press of Up or Down counts, OK right after Down opens the
  channel you are on, the highlight stays where it is when a new hour begins, and long lists scroll with less effort.
  Contributed by @KingHavok. (#257, #259, #269, #275, #279)
- **The highlight no longer gets lost in the menu of the TV layout:** not after Back from Search, and Left from the first
  filter in the Library goes to Library, not to Live TV. Contributed by @KingHavok. (#263, #265)
- **Large TV guides are read in about half the time,** and OpenTV starts with less work. Contributed by @KingHavok.
  (#261, #271, #273, #277)

## 0.19.2

### Fixed

- **OpenTV no longer runs out of memory while it fetches a large provider's lists.** Every few hours it asks your
  provider for all channels, films and shows, also while you watch. It used to take each list into memory as a whole.
  With a provider that has tens of thousands of films, that took over 200 MB more for a while, and a television with
  little memory closed the app in the middle of a programme. The lists are now read and stored bit by bit, which takes
  about 50 MB. Large playlists need far less, too, and so does opening the details of a film or show. Reported by
  @branses. (#236)
- **The guide and the remote keep up while a new provider's channels come in.** The guide could say that the first
  import had failed although it hadn't, and it took the remote from somebody who was on the way to Settings. When Sports
  appeared above the group you were on, Down could stay where it was. Contributed by @KingHavok. (#239)
- **Interlaced channels, European ones above all, move more evenly on TV boxes with an Amlogic chip.** Such a chip makes
  two pictures out of each interlaced one. When both fell on the same refresh of the screen, one of them was left out,
  and the channel stuttered without a single frame counted as dropped. Now every picture gets a refresh of its own. If
  an HD channel still stutters on your device, please send us a photo of Stats. (#156)
- **After Back, the highlight is on the film or show you opened, however quickly you opened it.** If you did so in the
  first second and a half after the page came up, it used to be somewhere else on the page.

### Added

- **Multiview says when your device can't keep up.** With too much to decode, pictures stood still for seconds without a
  word. Now a note says that the device is the reason, and what helps. Suggested by @KingHavok. (#207)
- **Stats shows what your device makes of a channel:** the format of picture and sound, the decoder, how many pictures a
  second reach the screen, and the longest time one of them stood still. (#156, #207)

### Changed

- **In Lite mode, the channel comes first when you open OpenTV.** If the lists were due to be fetched again, that used
  to start just before the channel did. Now it waits until you have stopped watching, for up to four hours.
- **In Lite mode, the player keeps at most about 50 MB of a channel ready.** That is some 50 seconds in HD, and less in
  4K. Until now it was up to 144 MB on every device.
- **The note about a crash says more:** how much memory OpenTV had, which page was open, and whether it was fetching the
  lists at that moment.

## 0.19.1

### Fixed

- **"Pause & rewind live TV" no longer fills the memory.** With that switch on, OpenTV kept the last two minutes of the
  channel in memory, although nothing used them any more. With an HD channel, that could be up to 140 MB, and time and
  again the player had next to nothing left in reserve. On a box with little memory, the picture could freeze and OpenTV
  could close. Pausing and going back work as before, and the playback buffer you choose in the settings now counts for
  these channels too. Found after a report by @branses. (#236)

## 0.19.0

### New

- **While you cast, the phone is a proper remote control.** It has buttons to go back and forward, and for subtitles:
  load a file, or pick one that your media server has for the film, and correct their timing if they are early or
  late. Subtitles that were on when you started casting come along. Two limits: subtitles inside the film's own file
  can't be switched on from the phone, and on a TV with DLNA their look is up to the TV. Reported by @jwvary. (#132)
- **Skip channels that don't start,** if you like. OpenTV then tries another copy of the channel, and if there is none,
  goes on to the next channel by itself. It stops after ten in a row, and sooner if your provider can't be reached. It
  is off until you switch it on: Settings → Live TV & reminders. Suggested by @nasifmuhammed2000-bot. (#112)
- **A decoder for each channel.** If one channel stutters or has a wrong picture, choose the hardware or the software
  decoder for it alone: press Aspect while you watch, then "Decoder for this channel". It also says which decoder is in
  use. Suggested by @SileC. (#156)
- **The guide says which day it is.** Above the channels you now see today's date and the time. On the time line, every
  time that isn't today's has its date beside it, so you know where you are past midnight or a few days ahead.
  Suggested by @usr20210909. (#233)
- **Choose whether OpenTV tells you about new versions.** Until now it always offered them when you opened the app. If
  you'd rather look yourself, switch that off: Settings → About → "Tell me about new versions". Important versions,
  such as security fixes, are still announced. Suggested by @usr20210909. (#232)

### Changed

- **OpenTV spends less time looking for sport.** After each update of the guide it checks whether there is any sport in
  it, for the Sports entry in Live TV. It now stops at the first match, which takes less than half as long with a large
  guide and leaves a slow box more room for everything else. It also goes by the guide times you corrected. By
  @eugeneogongo. (#230)

### Fixed

- **HD channels that come straight from a TV tuner run more smoothly.** Many broadcasters send each picture in two
  halves. On channels that arrive just as they are broadcast, for example from Tvheadend or an HDHomeRun, OpenTV could
  lose the second half or show the picture at the wrong moment, which looks like a stutter. It now puts both halves
  together first. If a channel still stutters, please tell us. Reported by @SileC. (#156)

## 0.18.0

### New

- **Lite mode, for devices with little memory.** The guide shows no moving picture, updates of the channels and the
  guide wait while you watch, and Multiview stops at two channels. Where there is little memory it switches itself
  on, and says so once. Anywhere else you can switch it on yourself: Settings → Display & playback.
- **If OpenTV closes unexpectedly, it makes a note of what happened.** It tells you at the next start. You can read
  the note, delete it, or send it: on a TV by scanning a code with your phone, on a phone with a button. GitHub then
  opens a bug report with the note already in it. Nothing is sent by itself, and addresses, names and passwords are
  taken out. You also find the note in Settings → About.
- **A clock while you watch,** if you want one, in the top left or the top right corner. There is a setting for live
  TV and one for films and episodes, both in Settings → Display & playback. By @KingHavok. (#184, #199)
- **Hide a channel right in the guide.** Hold it and choose "Hide channel". The highlight goes to the one above, and
  a message says where you can bring the channel back: in Settings → Channels. For one of your favourites, or a
  channel that is being recorded, OpenTV asks first. By @elsimer-flvs. (#222)

### Fixed

- **The bar in the player names what is on now.** If you stayed on a channel, it went on showing the programme
  that had ended meanwhile. By @eugeneogongo. (#229)
- **Changing channel hangs up on the old one first.** OpenTV asked for the next channel while the connection to the
  last one was still open for a moment. A provider that allows only one could refuse it. A stricter test by
  @eugeneogongo brought this to light. (#227)
- **Two sports channels in Multiview stop less often.** Each picture fetches more, and earlier, and all of them
  share the memory there is. They may take a little longer to appear. By @KingHavok. (#207)
- **The guide is lighter while it is being updated.** Every few programmes that came in made OpenTV read the whole
  page again, which kept a weak box busy. By @eugeneogongo. (#225)
- **In Arabic and Persian, the arrows beside "Today" point the right way.**
- **Pause works from the first moment of a film.** While OpenTV was still looking up where you had left off, a press
  on Pause was forgotten, and the film began anyway.
- **"Open Live TV on Favourites" says what it does.** The old text was out of date.

## 0.17.5

### Fixed

- **Search is much quicker with a large guide.** It went through the titles and the descriptions of all programmes
  in one go, and that takes seconds on a weak box. Now the titles come first, in a tenth of the time, and
  programmes with your words in their description only follow. For channels, films and shows it no longer
  fetches thousands of complete entries, but only those that it shows, and so needs less memory. Reported by
  @eugeneogongo, who made the second part as well. (#181)
- **Multiview shows all its pictures again in Arabic and Persian.** In 0.17.4 only the large one was there, and
  the small ones were outside the screen. Two texts that said left for right there, or right for left, are
  corrected as well.
- **"Watch" on the small picture opens the channel in the picture.** It opened the one that was highlighted in
  the list, which can be another. Reported and fixed by @eugeneogongo. (#182)
- **Page up and page down take the highlight along,** in the guide and in the categories. Until now the next
  arrow key threw you back to where you had come from. Reported by @Voyager-III, fixed by @KingHavok. (#193)
- **The guide opens on the group of the channel you watched last.** It began with the first group, whatever
  the small picture showed. If you start with your favourites, that stays. By @KingHavok. (#209)
- **Back from Multiview brings the channel you were watching.** If you had changed channels before, it brought
  the one you had begun with. By @KingHavok. (#208)
- **A channel that stalls no longer gives way to another country's channel of the same name.** OpenTV looks for
  a better copy then, and took a `DE| Movies` for one of `UK| Movies`. The country counts now, and so does
  the region where the guide tells it. By @KingHavok. (#208)
- **A guide that can't be downloaded is not tried again at every start,** but after a quarter of an hour at the
  earliest. And if OpenTV opens straight into your last channel, the guide waits for half a minute, so that a
  large one doesn't get in the way of the picture. By @KingHavok. (#215)
- **Multiview blames your provider only when your provider refused.** It said so for other faults too. And a channel
  that sends something else than its address promises is now tried the other way, and plays. By @KingHavok. (#216)
- **A film you open while casting goes to the TV as well,** just like another channel does. Until now you had to
  stop casting and begin again. If you have started the film before, OpenTV asks where to go on first, and the
  channel stays on the TV until you have answered. Reported by @jwvary. (#132)
- **A recording you play on the phone while casting is no longer hidden behind the casting page.**

## 0.17.4

### Changed

- **On a TV, the buttons of the live player are as big as the ones in films.** They used to shrink until all of
  them fitted in with their names, and that was too small to read from the sofa. Now the icons have their full
  size. Names are there as far as there is room, and every button says its own while the remote is on it.
  Asked for by @usr20210909. (#179)

### Fixed

- **On a TV in Vietnamese or Arabic, opening the categories no longer closes OpenTV.**
- **In Arabic and Persian, Left and Right on the remote go the way the screen does.** It is a mirror image there:
  the categories are on the right, and the programmes run to the left. Yet Left opened the categories, and the
  programmes were out of reach. The same goes for the Sports page, the channel manager and Multiview.
- **Two guides for the same channels no longer show every programme twice.** That happened with two accounts
  from one provider, or with a guide of your own that uses the provider's channel ids. The second copy was
  also at the wrong hour, one after the other as they stood. Now each channel goes by one guide: your own
  first, then your provider's, then the free ones. Where that one has nothing, the next one fills in. It is
  the same in the player, in the search and on the Sports page.
- **A series records each episode once.** One that two guides have a few minutes apart was booked twice. And
  if the guide was updated while an episode was being recorded, a second recording of it began, and one that
  you had stopped began again. When the guide moves an episode by a few minutes, its booking now moves along.
- **A recording of a locked channel asks for the PIN.** When a planned recording begins, OpenTV goes over to
  it by itself, and it did so past the PIN, also for channels from a category that is hidden behind it. The
  same goes for the recording's notification. Now the PIN comes first, and what you were watching stops
  meanwhile, so that the recording has your provider's line to itself.
- **OpenTV goes over to a recording every time.** While the guide was being updated, it sometimes stayed
  where it was. And if it was opened for a recording, the channel you had watched last could come up on top.
- **Leaving a recording that is still running no longer disturbs it.** Back in the guide, the small picture of
  the last channel started for a moment. If your provider allows only one stream, that could end the recording.
- **"Jump from the last channel to the first" works in the player's channel list too,** the one that Left
  opens while you watch. Until now it did so in the guide only. If the channel you watched before is on top
  of that list, Up leads there first, and then to the last channel. Reported by @usr20210909. (#174)
- **The subtitle file you picked last is the one that stays.** With two picked in quick succession, it could
  be the other one.

## 0.17.3

### New

- **"Continue watching" keeps your show, with the next episode.** Until now a show was gone from there as
  soon as an episode had ended, just when you would look for it the next evening. Now its next episode is
  there, from its start, on Shows and in My Views. Each show is there once, the one you watched last comes
  first, and after its last episode it goes. An episode that you only ticked off doesn't bring a show in.
  Shows from Stremio add-ons are there while you are in the middle of an episode, as before.
- **"Continue watching" on Shows says which show it is.** There was only the episode's name.
- **Numbers in front of the channels, also when your provider gives none.** OpenTV then counts the channels in
  the list. Type a number on the remote while you watch, and you are there. If you'd rather not see them,
  switch off "Channel numbers" in Settings, Display & playback. Suggested by @usr20210909. (#175)
- **Jump from the last channel to the first.** A new switch in the same place, off to begin with: in the
  guide, Down on the last channel then goes to the first one, and Up on the first goes to the last. For the
  buttons above the guide, press Right and then Up. Suggested by @usr20210909. (#174)

### Fixed

- **The remote's menu key (☰) opens a channel's menu that you can use at once.** Since 0.14.0 the menu came
  up, but nothing in it could be reached until you had pressed OK. Now its first entry is highlighted, and
  so it is after you have held OK. In the simple list the key works too, where it did nothing before.
  Reported by @usr20210909. (#173)
- **The PIN lock reaches every copy of a channel.** The same channel stayed open in another category, and
  from another provider. Now all of them are locked and unlocked together. What you have locked already is
  completed by itself.
- **A reminder asks for the PIN too.** The way its notification opens a channel let one through from a
  category that is hidden behind the PIN.
- **After a restart, a channel from a hidden category doesn't come back without the PIN.** If you had
  watched it last, the small picture in the guide went on with it.
- **"Switch" in a reminder no longer leaves the picture black** when you are watching something else. The
  channel changes, and Back leads to where you were before. A film stops, and Back leads you to it again.
  If a recording would be cut short, OpenTV asks first.
- **"Continue watching" no longer forgets what you left part-way.** A film or show was gone from there after
  thirty others, finished ones included, which doesn't take long with short children's programmes; in My
  Views after two hundred. Now only what you can carry on with counts: Movies and Shows have room for thirty
  of those each, and My Views has all of them.
- **"Continue watching" leaves out providers that you have switched off.** Their films and shows stayed
  there. They are back when you switch the provider on again.
- **"Watch now" on the page of a show no longer jumps over an episode you left part-way**, if you watched
  a special in between. And if you watch a show again after you have seen all of it, it goes on with the
  next episode instead of the very first.
- **Back pressed twice in a row leads to the poster again.** On the way out of an episode and of the show's
  page, the highlight could end up on "All" at the side.

## 0.17.2

🎄 **Happy Christmas, and thank you for all your support!** To everyone who reported a fault, sent an idea, translated, wrote code or chipped in: you made OpenTV what it is today. Enjoy the holidays!

### New

- **You can see at a glance which episodes you have watched.** They say "Watched" and step back, so the
  next one to watch stands out. Only those have a tick now; the others have an empty circle, which you
  can still press to tick an episode off yourself. Each season says how many of its episodes you have
  watched, such as "3/8". The same goes for shows from Stremio add-ons, and for what you have
  downloaded, in the Library.
- **Update one guide at a time.** Every guide in Settings, TV guide has its own Update button, which turns
  into Cancel. It says how far the download is, when the guide was last updated and what that brought, or
  why it failed. Adding a guide no longer downloads all the others again. By @KAH-Rhyme. (#161)
- **A guide that is switched off is hidden.** Before, it only wasn't updated any more. Now its programmes no
  longer show in the guide, Search, catch-up and Sports, and its channels use another guide that has them.
  Switched on again, it is back at once. By @KAH-Rhyme.

### Fixed

- **The next episode starts by itself, whatever comes next.** Four things used to get in the way:
  - An episode you had begun before. It stopped at the question where to start, and waited for an answer.
    Now it goes on from where you left it after ten seconds, unless you press a key.
  - A provider that doesn't number its episodes. The rest of the season was passed over. OpenTV now numbers
    them itself, from the title or in the provider's order.
  - A file that breaks off just before its end. The picture stood still for minutes, while OpenTV tried again
    and again. Now the next episode follows after half a minute.
  - An episode that came out after you last opened the show's page. OpenTV now asks the provider again when it
    knows of no next one.
- **Many more channels find their programmes in a guide you add yourself.** Three things used to get in the
  way, and a channel was left without a guide:
  - The guide has it twice, as "ZDF" and "ZDF HD". Now it gets the one that is nearest in quality.
  - Another guide lists it too, but doesn't know what is on. Tvheadend's own guide lists all its channels,
    for example.
  - The guide puts the number first, as many American ones do: "13 KERA", and only then "KERA". OpenTV now
    reads all the names of a channel.

  Thanks to @SileC. (#156)
- **Very large guides can finish.** A download no longer stops after 5 minutes, as long as something keeps
  coming. By @KAH-Rhyme.
- **Out of the Library, the next episode plays from the Library too**, if you have downloaded it. It used to
  come from the provider, which doesn't work without internet.
- **After the last of the specials, the first season no longer starts by itself.**
- **Shows from Stremio add-ons have their episodes right after the app starts.** Now and then such a page
  said that there were none, and the player didn't know the next one.

### Thank you

**Code and translations:** @Amaru221, @chewablemonkey, @Datacus1, @elsimer-flvs, @eugeneogongo, @jagjordi, @KAH-Rhyme, @Keldarne, @mithunskumar, @nedarta, @neutr0nslayer, @sekmo, @serajr and @T3lo5.

**Reports, ideas and suggestions:** @Alex1617-cy, @aniel300, @backy-commits, @BenS12362, @blacklabelpaul, @bobbrook2000, @burakozarslan, @catbaert, @coder966, @Cutolds, @darkknight7777777, @darpit33, @devertemon, @DisabledAbel, @DrekAnon, @drewmerc, @e-cuni, @EvanTalos, @Eyma88, @filpgame, @fiobig, @hasafly, @icelikespy, @jeffdoria, @jeroen68-star, @jwvary, @kimjez11-ctrl, @LITUATUI, @murre87, @omit66, @pablocesar87, @pitinagasolina, @preseagpt-glitch, @qwertiger, @reghukwa, @SavaLione, @shiruken, @SileC, @thirud4a4, @tiny-e, @Trevyjano, @umutavcilarbnd-source, @usr20210909, @vanginger, @vce93 and @WerctFourth.

## 0.17.1

### New

- **More channels and longer descriptions in the guide.** There is a new switch, "Compact guide", in
  Settings, Display & playback, under Guide. With it on, a 1080p TV shows 8 channels instead of 4, and up
  to 6 lines of a programme's description instead of 2. The letters stay as big as they are. The rows are
  lower, the part above the guide leaves out the channel's name and what is on next, and the side menu
  stays hidden until you go left. A phone held upright looks the same with it on. Idea by @usr20210909.
  (#162)

### Fixed

- **"Channels that fit on screen" is right at every size.** For a few combinations of Interface size and
  Guide size, the settings said one channel too many or too few.

## 0.17.0

### New

- **Cast to a TV that has DLNA.** That is most smart TVs, older ones and those without Google Cast as
  well. They are in the same list, under the Cast button in the player, and take channels, films and
  episodes. A TV like that can't open a channel the way most providers send it, so your phone turns it
  into one steady stream, and goes on with it when the provider breaks off. A film goes on where you
  left it, and has a time bar on the phone. The TV may ask whether your phone is allowed to show
  something. What it can play is up to the TV: some old ones have no HEVC (4K) or Dolby sound.
- **The phone's volume buttons turn the TV up and down while you cast.** For Chromecast and DLNA alike.
- **Playlists of Tvheadend.** An address with the login in it now works, such as
  `http://name:password@host:9981/playlist/channels`, and so do its logos, channels and recordings. The
  login goes to that server only. The guide has an address of its own, under Advanced:
  `http://name:password@host:9981/xmltv/channels`. Idea by @SileC. (#156)
- **Restore a backup on the very first screen.** The button stands next to "Copy from another device", so
  a new device doesn't need a made-up provider first. Idea by @qwertiger. (#150)
- **See what's on before you play it.** There is a new switch, "Show the description first", in Settings,
  Display & playback, under Guide. With it on, the first tap on a channel, or OK on a remote, shows what
  is on and what it's about, and the next one plays it. The box you open from a programme now has its
  description too, whether the switch is on or off. Idea by @hasafly. (#152)
- **Other apps' music stops when you play something.** A channel, film or recording no longer plays over
  the radio or a music app. For a phone call OpenTV pauses, and goes on by itself afterwards. Idea by
  @hasafly. (#151)

### Faster

- **Live TV shows your channels straight away.** They no longer wait for the programme guide, which
  follows a moment later. Thanks to @eugeneogongo. (#159)
- **Big playlists take less memory.** Refreshing a provider, and opening Movies and Shows, no longer loads
  everything about every title at once. Thanks to @eugeneogongo. (#157, #158)
- **No long wait where IPv6 doesn't work.** If one of a provider's addresses leads nowhere, OpenTV tries
  the next one after a quarter of a second instead of 15 seconds. Thanks to @eugeneogongo. (#153, #154)

### Fixed

- **Favourites no longer show up twice** after importing a backup or copying from another device, when
  several providers have the same channel. Many that are doubled already are put right when the app
  starts. (#155)
- **A provider restored without its login switches on once you type that in**, and its favourites come back
  with it. It used to stay off until you switched it on yourself.
- **Live TV says why it is empty** when a provider's channels couldn't be loaded.
- **Pause, volume and Stop still work after you change channel while casting.** The TV no longer heard
  them, and your phone went on calling it after you had stopped. This was so for Chromecast as well.
- **The guide's preview stays off while you cast.** It went on as a second stream, and some providers
  allow only one.
- **Play, pause, rewind and fast forward on a remote work in films and episodes.** They only did for
  channels.
- **A channel that many providers have shows all of them under "Record from".** The last ones were
  squashed into a line.
- **A phone's volume buttons work at the first press in the player.** With the player's buttons hidden,
  the first press only brought those up, and nothing got louder or quieter.
- **A tap in the list of TVs goes to the TV you meant.** A TV that answered late could push the others
  along just as you touched the list, and the picture came up on the wrong one.

## 0.16.2

For Google Play. In use, nothing is different from 0.16.1.

### Fixed

- **New phones with large memory pages.** Some new Android phones have memory pages of 16 KB instead of 4.
  The decoder for Dolby and DTS sound wasn't laid out for them. Android can then warn about the app when it
  is opened, and such sound may stay silent.
- **Boxes that only have a network cable.** Google Play would have kept the app from them, because casting
  asks about Wi-Fi.
- The app is 1.2 MB smaller. It carried tables of a library that it never used.

## 0.16.1

### New

- **"Include hidden" in Search.** Off by default. With it on, Search also finds channels that you have
  hidden one by one, and films and shows in hidden categories. What is behind the parental PIN stays
  out, and so do Live TV categories that are switched off. Thanks to @elsimer-flvs. (#145, #147)

### Fixed

- **A hidden category of Movies or Shows is hidden everywhere.** What is in it no longer turns up in
  Search, in the rows at the top of Movies and Shows, under "More like this" or on an actor's page. For
  the channels of Live TV that is so since 0.16.0. Favourites, and what you have begun to watch, stay in
  My Views. Thanks to @elsimer-flvs for the part in Search. (#145, #146)
- **The end of a film you cast isn't missed.** Now and then the phone went on as if the film were still
  on the TV.
- **Bahasa Indonesia.** The app stayed in English on a device set to Indonesian, and for anyone who chose
  it in Settings.

## 0.16.0

Cast to a TV. Films and shows from Stalker portals and Stremio add-ons. Add your own Plex, Jellyfin or
Emby server, or an HDHomeRun tuner. Set up a second device in one go. Record to a NAS over NFS. Radio,
sports, skip intro and new colours. Choose what the arrow buttons of your remote do. And a channel
that breaks off comes back by itself, whether you are watching, pausing, recording or casting it.

### New

- **Cast to a TV.** On a phone or tablet, the Cast button in the player sends a channel, film or
  episode to a Chromecast, a Google TV or another TV with Google Cast on the same Wi-Fi. The phone
  fetches the stream and passes it on in a form the TV can play. Channels a Chromecast can't play by
  itself work that way, and your provider's address and login stay on the phone. Keep the phone on
  the Wi-Fi while you cast; its screen can be off. (#132)
- **Films and shows from Stalker portals.** They are in Movies and Shows now, next to those of your
  other providers, and can be searched, resumed, downloaded, cast and opened in another player like
  any other. A big portal takes some minutes to read the first time. You can watch what is there
  already, and after that only what is new is fetched. (#9)
- **Browse your Stremio add-ons.** An add-on with lists of its own now stands beside your providers at
  the top of Movies and Shows: a row for each list, its genres, a search, and a page for every title
  with its seasons and episodes. Press Watch now and all your add-ons are asked what they have to play
  it from. If there are several streams you choose one, and the next episode goes on with the same
  kind. It needs no TMDB key. OpenTV plays links, not torrents. (#101)
- **Set up another device in one go.** Settings → Sync with other devices → Copy everything gives
  your providers with their logins, favourites, channel order, settings and watch history to another
  OpenTV on the same Wi-Fi, encrypted and behind a code. A new installation offers it on its first
  page. Backups can now be saved to your NAS too, and restored from there. (#10)
- **Record to a NAS over NFS.** Recordings, downloads and backups can go to an NFS share as well as to
  SMB. OpenTV lists the folders your NAS shares and, if it is turned away, tells you which setting to
  change there. (#19)
- **Your own server and TV tuner.** Add provider now takes Plex, Jellyfin and Emby servers and
  HDHomeRun tuners next to IPTV providers, and looks for them on your network. Plex is linked with a
  short code you type at plex.tv/link, Jellyfin takes a password or a Quick Connect code, and a tuner
  needs nothing at all. Films and shows come with what you have already watched, and what you watch
  here is ticked on the server too. Live TV from Jellyfin, Emby and the tuner joins the guide and
  can be recorded and paused like any other channel.
- **Radio has a tab of its own.** If your provider has radio stations, a Radio tab shows them:
  favourites first, then by group, with what's on now. A station plays on a screen with its logo
  and, if the station sends it, the song. It keeps playing with the screen off or another app in
  front, with controls in the notification, on the lock screen and on a headset. It stops when a
  channel or film starts, and gives its connection back after a minute on pause.
- **Sports from your own guide.** When the guide has sport in it, Live TV has a Sports entry under
  Favourites: on now, later today, tomorrow and day by day, each match once with its channels. Watch
  what is on; be reminded of, switch to or record what is to come.
- **Skip the intro.** A Skip button appears when an intro or a recap starts. In Settings → Display &
  playback you can have them skipped by themselves instead, or never. The times come from the file
  or from your media server. Where there are none, mark them once with Intro times on the player
  bar and they count for the whole season, or let OpenTV ask IntroDB, which is off until you switch
  it on. When it is known where the end credits start, the next episode is offered there.
- **See what you have watched.** An episode has a tick, or a line that shows how far you got, and a
  button to put the tick on or take it off. A show's page starts with the episode to carry on with:
  "Resume · S1E3", or "Watch now · S1E4" once that one is finished.
- **Subtitle timing and style, and a sound delay.** Show subtitles sooner or later, and choose their
  size, colour, background, edge and height. If the words and the lips don't match, Sound delay in
  the player puts it right.
- **New colours.** Teal, violet, red, orange and graphite join the colour themes. From Android 12 a
  phone can also take the colours of your wallpaper. "Pure black background" is for OLED screens.
- **Choose what the arrow buttons do.** Settings → Live TV & reminders → Remote buttons gives Up, Down,
  Left and Right another job while a channel is full screen, such as rewind and forward on a remote
  that has no buttons for them. The bar of the live player also has a Channels button now, and can be
  swiped along when it is too long for a phone. (#138, #139, thanks @KAH-Rhyme)
- **Three switches you asked for.** In Settings → Display & playback, "Full screen" hides Android's own
  bars in the whole app, which helps on tablets and car screens (#143), and the question "Leave OpenTV?"
  can be switched off (#141). The one about recording in the background now has "Don't ask again", for
  devices that don't offer that permission; Settings → Recording brings it back (#142).

### When a channel breaks off

- **Live TV comes back by itself.** Many providers end a channel by closing the connection, for
  instance when they restart. The picture then froze for good, without a word. The channel is now
  opened again, at once and then less and less often for about two minutes. If it takes longer, you
  can read what is wrong and try again yourself.
- **Paused live TV goes on exactly where you paused it.** It used to jump some seconds ahead, and it
  stayed on the last picture for good when the channel broke off or an advert break began.
- **Recordings get over a break.** On channels sent in pieces (HLS) the first longer break ended the
  recording, booked or not. A booked recording now keeps trying until its programme ends, and one
  you started yourself for about two minutes. If nothing came, the list says why.
- **Recordings and downloads to a NAS get over a break too.** The shortest break in the connection to
  the NAS ended a recording as failed, and what was there couldn't be played. OpenTV now waits up to
  five minutes and goes on where it was. If the NAS or the storage is full, what was recorded can be
  watched and the list says why it stopped.
- **A recording can't fill the storage with an "off air" clip any more.** Some servers send a few
  seconds of video in place of a channel and hang up. OpenTV asked again without a pause and saved
  the same clip until there was no room left.
- **Films and episodes carry on from where they stopped** after a lost connection or standby, not
  from where you had started watching.
- **Reasons you can read.** When a Stalker portal refuses a channel, its reason is shown, such as
  too many devices on the account. A portal that can't be reached is no longer called a wrong MAC
  address. A tuner says at once that there is no signal or that all its tuners are in use.

### Fixed

- **A crash when coming back from a channel to the guide.**
- **A black screen when opening a channel on a phone held upright.** Turning the picture on its side
  could stop the channel just as it started.
- **Names in other alphabets.** OpenTV compared only the Latin letters and the digits of a name. In
  Russian, Greek, Arabic, Hebrew, Hindi, Thai or Chinese lists it took different channels, categories
  and films for copies of each other and showed one of them, and hardly any had a guide. Every
  alphabet counts now.
- **What is hidden behind the PIN stays hidden.** Channels of a category hidden in Parental controls
  could still be found with Search and played, and turned up in the Multiview picker. The lock now
  also holds after the provider is added again or the playlist mode is changed.
- **Two providers' categories are kept apart.** Where both used the same number, each category showed
  the other's channels as well, and in the "Original" playlist mode the app could close.
- **A backup without logins** no longer holds the addresses of Stremio add-ons that you have set up for
  yourself. Such an address can contain the key of a debrid account. If you gave an older backup to
  anybody, change that key.
- **Films with a % in their name** closed the app when you played them, and a + in the address of a film
  was lost, so it didn't play.
- **Recordings and downloads** keep their names in every alphabet, and never overwrite another file. Two
  films of the same name used to end up as one.
- **A new password or address reaches everything.** Films, shows and booked recordings that were
  already stored kept the old login and stopped working. A refresh now updates them.
- **Movies and Shows keep to the provider you choose.** Only the list of categories did; the rows
  showed every provider, switched-off ones included. Each page now offers only the providers that
  have something for it, and "Continue watching" no longer hides above the top of the page.
- **Films and shows of a provider added later** appear without restarting the app.
- **Stalker portals:** Live TV no longer opens on an empty "All" that loads for ever, and the guide
  preview, "Try again" and recordings ask for a fresh link each time.
- **Channel numbers like 5.1** are shown, and can be typed as 51.
- **A guide you pick for a channel yourself** shows in the player too, and for every copy of that
  channel. What you have picked already is taken over with the next refresh. (#140)
- **Up and Down stop at each channel once** when the app opens on the channel you watched last. They
  used to stop at every copy that your playlists have of it. (#140)
- **The player names the right programme** when two providers have a channel of the same name.
- **After adding a provider the app opens on it.** If nothing could be loaded, "Provider setup" opens
  that provider, so a mistyped password can be put right, and trying again doesn't add it twice.
- **Setting up from a phone:** the address under the QR code works when it is typed, and a wrong digit
  in the TV's code no longer wipes what you filled in.
- **With a remote:** after Back the highlight is on the film or show you had opened and no longer in the
  menu. The buttons beside an episode can be reached. The choice of provider on Movies and Shows no
  longer starts out of sight. The highlight stays where it was on the Providers page, one press of Back
  closes a panel in the film player, and a box that calls itself a tablet gets the text boxes of a TV
  when "TV — remote control" is chosen.
- **Text boxes** start with the cursor behind what is in them, so it can be corrected right away.
- **Easier to see:** switches that are off, text boxes, chosen buttons, and the words in highlighted
  rows of the player's menus.
- **Dark or Light:** choosing one no longer leaves the settings, and Android's own bars match it.
- **The question about a running recording** only comes when watching would really cut it off, and
  "Watch live" stops that one recording instead of all of them.
- **Reminders** are no longer offered for a programme that is already on.
- **An episode left at its credits counts as watched**, and the next one shows its number.
- **Subtitle files you load yourself** are really shown when the film has subtitles in your language
  too, and are still there after standby.
- **A stopped channel gives its connection back at once**, which helps on accounts that allow only
  one.
- **A recording stopped in the moment before it began** no longer leaves the app "recording".
- **My View** shows one card for several copies of a film, and Continue watching isn't pushed out by
  titles that were only ticked.
- **Device sync** with a long history is about ten times faster, and matches the channels of Stalker
  portals too. With mobile data or a VPN on, it shows an address that the other device can reach, as do
  the pages for a phone or computer.
- **Restoring a backup** goes on when you leave the page, and works with files over 20 MB.
- **The programme window scrolls**, so every button can be reached on a small screen.
- **On a tablet** Android's own bars no longer lie over the lowest line of a page.
- **The tabs of a phone** show their whole names, and two providers without a name of their own are
  numbered.
- **Every new screen is translated** into all 31 languages.

## 0.15.8

- **The screen stays awake while something is playing.** Each playing screen (live TV, films,
  Multiview and the guide's preview) used to switch the keep-awake setting on and off for itself.
  When one handed over to another, the screen being left could switch it off after the new one
  had switched it on, so the phone dimmed or the box's screensaver came up mid-programme. Opening
  Multiview from the player did this every time. They now share one count, and the screen is
  released only when the last of them has gone. (#136)

## 0.15.7

- **Up to four channels in Multiview on phones.** Phones were limited to two. A phone can now show
  up to four, still within what its memory and video decoders can handle. The first time you go
  past two, a short note explains that more streams can stutter, warm the phone, use more data and
  run into your provider's limit on streams at once. (#132)
- **Tidier external player button in the film and episode player.** It's now just the ↗ icon, the
  same size as the other buttons; on a phone the full label wrapped onto four lines. On a TV the
  label appears when the button is highlighted. (#132)
- **Database safety:** the wipe-and-rebuild fallback is now limited to databases from the very
  first builds (version 1), which have no upgrade step. A schema change without a matching
  migration from any later version now fails loudly instead of silently wiping favourites,
  overrides and recordings.
- **Release safety:** the release workflow now refuses to publish without a signing keystore,
  and the CI build now also assembles the release APK so release-only breakage shows up early.
- **Update downloads are size-checked:** an in-app update whose downloaded file does not match
  the size the release advertises is rejected instead of being handed to the installer.
  (#127, thanks @chewablemonkey)

## 0.15.6

- **External player easier to find for films and shows.** Every episode now has an "Open in external
  player" button next to its download button, instead of only a long press that was easy to miss.
  The film and episode player has the same button: it pauses OpenTV and hands the video to your
  chosen app (VLC, MX Player…). VLC carries on from where you were. (#132)

## 0.15.5

- **Backups keep a copy of your playlists' channels.** If a playlist's website is offline when you
  restore a backup on another device, its channels now come from the copy in the backup and play
  straight away. They update as usual once the playlist is back online. A backup without logins
  only keeps copies of public playlists, because a provider's channel addresses usually contain
  your account. (#129)

## 0.15.4

- **Sound on channels with Dolby Digital, DTS or TrueHD audio.** Some HD and 4K channels carry their
  sound as Dolby Digital (AC-3), Dolby Digital Plus (E-AC-3), DTS or TrueHD. A TV box that has no
  decoder for that format, and no amplifier to pass it on to, played the picture in silence. OpenTV
  now carries FFmpeg's audio decoders and uses them when the device can't decode a format itself.
  The device's own decoders, and passthrough to a soundbar or amplifier, still come first. The
  download is about 3 MB bigger. (#125)
- **Lock single channels behind the parental PIN.** Settings → Channels now has a Lock switch next to
  Show. A locked channel stays in the guide, but shows "locked" instead of playing until the PIN is
  entered, by remote number keys, the d-pad or touch. Switching to another channel locks it again.
  If no PIN is set yet, locking the first channel asks you to choose one. A locked channel is not
  previewed in the guide, and its catch-up, recordings, multiview tiles and external players wait
  for the PIN too. Locks are kept in backups. (#126)

## 0.15.3

- **Playlists that name more than one guide now load all of them.** A playlist header like
  `url-tvg="https://…/epg1.xml.xz,https://…/epg2.xml.xz"` was read as one address, which doesn't
  exist, so the guide failed with "HTTP 404" and nothing matched. Each address is now downloaded
  and they make one guide together. The same works when you type several addresses, separated by
  commas, into a provider's guide field or an extra guide. (#115)
- **ClearKey videos whose manifest only names Widevine or PlayReady now play.** Some services
  (on-demand videos from Kaltura, for one) put the key id only under their Widevine and PlayReady
  entries. With the ClearKey keys from the playlist, Kodi plays them, but OpenTV found nothing it
  could use and the video never started. It now uses the playlist's keys for these too. Live
  channels that already worked are unchanged. (#116)

## 0.15.2

- **No more crash on Refresh with a very big provider.** With thousands of channels, "All channels"
  kept every programme of the day for every channel in memory, and a Refresh briefly held a second
  copy while it rebuilt the guide. On a TV stick that ran out of memory and the app closed. The
  guide now only reads the programmes for the channels on screen and a few pages either side, and
  fetches more as you scroll, so it uses about the same memory whether your provider has 500
  channels or 20,000. Categories, favourites and search look and behave exactly as before. A guide
  update also tells the channel list about newly matched channels in a few steps instead of one
  per channel, which makes the first load after adding a big provider smoother.

- **No more doubled-up programmes after the guide changes.** When a provider moved a programme
  (8:00 to 8:05, say) or dropped one, the old entry stayed in the guide next to the new one, so
  rows showed two overlapping programmes until they expired. A corrected title or end time was
  also ignored on refresh. Each refresh now replaces what it covers: moved, renamed and dropped
  programmes are updated, while earlier programmes kept for catch-up stay. Overlaps already on
  your device clear at the next guide refresh.
- **Backups keep public playlist addresses.** A backup made without provider logins cut every
  playlist and guide address down to the server (`https://raw.githubusercontent.com`), so a
  playlist restored on another TV loaded no channels. Addresses with nothing private in them, such
  as a list on GitHub or a free guide, are now kept whole and come back switched on. Provider
  links that carry a login or a personal token are still cut to the server, as before. (#120)

## 0.15.1

- **Back up & restore works on TVs with no file picker.** Many Android TVs (Philips and others)
  leave out Android's file picker, so "Save backup" only showed "No application can handle this
  action". OpenTV now saves the backup itself and tells you exactly where: in Download/OpenTV on
  Android 10 and later, in OpenTV's own folder on older Android, or on a USB stick if one is
  plugged in. Share is offered where the TV has an app that can take the file. "Choose a backup"
  then lists the backups it can find, newest first, to pick with the remote (or delete). TVs that
  do have the picker keep using it. (#120)
- **Settings → Content switches now mean "show this section".** Switching off Live TV, Movies or
  Shows hides its tab, leaves it out of Search (programmes from the guide too, for Live TV) and My
  Views, and stops it syncing, guide included for Live TV. Switching it off asks first, so a stray
  tap on the row can no longer hide a tab; switching it back on brings the tab straight back and
  syncs it. The last section on can't be switched off. This replaces 0.15.0's stopgap of keeping a
  switched-off tab while it still had content (#106).
- **Categories no longer take over Movies and Shows on a phone.** The side list of categories took
  more than half of an upright phone. On phones it is now one button above the posters, "Category:
  All", which opens the full list (with a box to narrow it when there are many) and closes once you
  pick one. With more than one provider, provider chips sit above it, as on Live TV. TVs, tablets
  and other wide screens keep the side list. (#114)
- XMLTV guides compressed with xz (`.xz`) now load, as do guides in a `.zip`; gzip keeps working. The format is recognised from the file itself, whatever the address or server says. (#115)
- Protected channels written with Kodi's newer DRM lines, `#KODIPROP:inputstream.adaptive.drm_legacy` and `#KODIPROP:inputstream.adaptive.drm` (ClearKey keys or a Widevine licence server, with its headers), now play. A DRM line OpenTV can't read is skipped for that channel instead of failing the playlist. (#116)
- `#EXTVLCOPT` header values in quotes (`http-user-agent="Mozilla/5.0 …"`) are now sent without the quotes, and the channel's User-Agent, Origin and Referer go with licence requests as well as the stream. (#116)
- **Sync over wifi no longer sends your provider login.** Sharing watch history to another device
  sent each film's full stream address, which for Xtream Codes includes the username and password.
  It now sends the same scrambled keys as NAS sync, and favourites, hidden channels and NAS
  recordings now come across too. It also lets the iPhone, iPad and Apple TV app sync with Android.
- **Back can no longer leave a blank screen.** Pressing Back twice quickly when leaving the player
  or a settings page could remove the main screen too, leaving an empty app or closing it without
  asking "Leave OpenTV?". Back now only ever leaves the screen you are on.
- **Fewer freezes on big playlists on slower TV sticks.** Each guide update compared the whole channel
  list on the thread that handles the remote; with thousands of channels that could freeze OpenTV long
  enough for Android to close it. That work now happens in the background.
- Settings → Display & playback now shows a small preview of the Live TV screen under Interface size and Guide size, shaped like your screen and drawn at the sizes you pick, with how many channels will fit. On a phone held upright it asks you to turn the phone sideways.
- **Moving through Live TV with the remote can no longer freeze the app.** When a press of up or
  down found nothing to move to on screen, the category list (and in some cases the guide) went
  looking through every remaining entry for one, building each as it went. With hundreds of
  categories or thousands of channels on a slow TV stick, a single press could take long enough for
  Android to report OpenTV as not responding. The category list now moves to the next entry itself,
  and the guide first scrolls the next row onto the screen, so a press never builds more than a
  screenful.
- **Right and down on the remote now take you into the Live TV guide.** With the category list
  open, pressing right could land on the Watch picture or the buttons above the guide (the day
  arrows, record, refresh, add) instead of the channels, and pressing OK there then jumped the
  guide to tomorrow. Down from those buttons could land in the side menu. Now right from the
  category list, right from the side menu when the guide is next to it, and down from any of those
  buttons all go to the channel shown at the top (or the first channel on screen). Up from the first
  channel now reaches those buttons, and left from the guide still opens the category list.

## 0.15.0

- **Watch up to four channels at once.** Multiview puts two, three or four channels on screen side
  by side or one large with smaller ones beside it, depending on what the box can play (a phone
  gets two). Add a channel from a channel's menu in the guide or with the Multiview button on the
  player bar. The channel you move to has the sound; OK on it offers full screen, swap, change or
  remove, and Back returns to the grid. Save a multiview under a name ("Football", "News") and
  bring it back in one press. If your provider refuses another stream, the tile says so: your plan
  may allow fewer channels at once.
- **Pause and rewind live TV.** With Settings → Recording → Pause & rewind live TV on, pause a
  channel and carry on where you left it, rewind, skip forward and jump back to Live; the bar shows
  how far behind live you are. Channels with their own rewind window use it; for others OpenTV
  keeps a copy on the box from the moment you pause, up to the rewind buffer you choose (5 minutes
  to 2 hours, 30 minutes by default), and deletes it when you change channel. The remote's
  play/pause, rewind and fast-forward keys now work in the player.
- **Live preview in the guide, on by default on a TV.** The guide plays the highlighted or current
  channel muted beside its programme details; it now starts on for TV mode and off for phone mode
  until you choose. How long it waits before tuning is set in Settings → Live TV & reminders.
- **Faster channel changing.** The wait before tuning after Up/Down or CH+/CH− is adjustable
  (instant to 1.2 s). The remote's Last key, or the new Last channel button on the player bar,
  flips between this channel and the one before. Number keys work on playlists without channel
  numbers (by position), and a Number button opens an on-screen number pad.
- **Open OpenTV when the TV starts.** Off by default and TV only. On Android 10 and later it needs
  "Display over other apps", which the settings page shows and opens.
- **Reminders that find you.** While OpenTV is open a reminder appears on screen with Switch and
  Dismiss (auto-switch reminders count down and change channel); when it is closed it arrives as
  a notification. Choose how early reminders go off, see and cancel them in Settings → Live TV &
  reminders, which also asks for the notification and exact-alarm permissions they need.
  Reminders survive a restart of the box.
- **Search the guide.** Search finds programmes by title and description, with what is on now
  first; pick one to watch, set a reminder or auto-switch.
- **Guide fixes per channel.** From a channel's menu: shift its guide earlier or later when the
  times are off, or pick its guide by hand when the name match is wrong. Extra XMLTV addresses can
  be filed under one provider, and the background refresh interval (3–24 h) is a setting.
- **Match the TV's frame rate.** On a TV, a new switch in Settings → Display & playback changes the
  screen to the programme's frame rate (24, 25, 50…) while it plays, so motion doesn't judder.
  Off by default, as some TVs go dark for a moment when they switch.
- **Playback speed for films and episodes.** A Speed button plays on-demand titles, catch-up and
  recordings from 0.5× to 2×.
- **Record the same time every day or week.** From a programme's record menu, "Record every day at
  this time" or "Record every week at this time" records that slot whatever the guide calls it,
  which also helps on channels with a missing or wrong guide. Series links now recognise a
  programme even when the guide adds "New:" or "(R)" to its title, and work for titles in any
  alphabet.
- **Record to network and cloud folders.** The recordings folder can be any folder the system
  picker offers, including network shares or cloud folders added by a storage app, and OpenTV says
  when the folder can no longer be reached.
- **Back up & restore.** Save providers, guides, favourite, hidden and renamed channels, channel
  order, settings, reminders, recurring recordings and saved multiviews to a file, and restore it
  on another box. Logins are only included if you tick the box and accept the warning; without
  them providers come back switched off, waiting for their login, and their channel choices are
  applied once their channels load.
- **Xtream servers with a path in their address work.** A server address such as
  `http://example.com:8080/iptv` now keeps its `/iptv` for logging in, the guide and every stream,
  instead of asking the bare host and reporting "no Xtream API" (HTTP 404). (#107)
- **Back on the remote leaves the app again.** Back in the guide returned to the last channel, and
  Back from that channel returned to the guide, so the remote could never get out of OpenTV. After
  backing out of full screen, Back in the guide now asks whether to exit, and Exit stops playback
  and closes the app. (#108)
- **Live TV and Movies keep their tabs.** Switching a content type off in Settings to sync faster
  also hid its tab, even with its channels or films still there and found by Search, which could
  leave a phone with only Shows. A tab now stays while there is something to show in it. (#106)
- **The guide describes the programme you are on.** Moving right along a row now shows that
  programme's time, title and description at the top of the guide, instead of always what is on
  now. (#105)
- **Removing a provider removes its guides.** Its own guide and any guide addresses filed under it
  no longer stay behind in TV guides with no Remove button; ones left by earlier versions are
  cleared when you open TV guides. (#109)
- **Every new screen is translated** into all 31 languages.

## 0.14.10

- **Hide channels by their prefix.** Many providers start names with a tag such as `US|` or `PL-VIP|`.
  Channel manager → Hide by prefix lists the tags in your own catalogue with a count and a few
  sample names. Tick the ones you don't want (or Select all and untick the ones you keep), check
  the review list, and those channels are hidden. Categories left with no visible channels switch
  off. Nothing is deleted, and it works offline with no list of countries built in. Channels
  without a tag are never touched. "Undo last filter" reverses the most recent run: it shows
  those channels again and switches those categories back on.
- **Hide by prefix reports what it really did.** A category that gained a channel during the review
  is spared, and the Done message and the undo count now leave it out. Undo no longer switches on a
  category, or shows a channel, that was already off or hidden before the run, and an Undo with
  nothing left to restore no longer says "0 channels restored".
- **Fewer wrong guides, more right ones.** `Comedy Central` and `Comedy`, or `Sky Cinema VIP` and
  `Sky Cinema`, no longer share a guide: `Central`, `VIP`, `International` and `Europe` are part of
  a channel's name, not a feed tag. A channel with decoration on one side only (`*** Sky Sports Box
  Office`) gets its guide again; divider rows are recognised by one rule for hiding and for the
  guide. Adult Swim's national feeds (`Adult Swim UK`, `Adult Swim Canada`) get their guide too.

## 0.14.9

- **A faster guide on slower boxes.** Moving through the guide with the remote no longer
  redraws every channel on screen at each press, and each channel only builds the programmes
  near the screen instead of the whole day, which helps most with big line-ups. (#2)
- **Switch off progress bars and strength marks.** A new switch in Settings → Display &
  playback hides the programme progress bars and the per-channel strength marks in the guide
  and channel list, for a lighter guide on older boxes. They stay on by default. (#72)
- **Fewer wrong guides.** The guide no longer pairs a channel with another one whose name merely
  starts the same way (`Bridge` with `Bridgeport Islanders`, a local `NBC 10 KNOXVILLE` with the
  network `NBC`, `ZDF` with `ZDF Info`). Divider rows and adult-marked channels get no guessed
  guide. A channel that now shows no guide can still be matched by hand.
- **`XXX|` channels in M3U playlists are kept apart from mainstream ones.** `XXX` is no longer
  read as a country code, so `XXX| Disney Channel` stops folding into `Disney Channel`. In an M3U
  playlist, an `XXX|` channel that shares its `tvg-id` with an earlier entry gets a new identity
  once, and loses its favourite, hidden and renamed state that one time.

## 0.14.8

- **Movies and shows load from more Xtream providers.** Panels that send their movie or series
  list in an unusual shape, name titles "title" instead of "name", or time out on the full list
  now load: when the full list fails or comes back empty, the app asks for it category by
  category, the way other players do. When the list really can't be loaded, Movies and Shows now
  say why (too slow, unreachable, too large, or the provider's error) with a Try again button,
  instead of claiming the provider has none. (#36, #9)
- **Channels without `.m3u8` in their address play.** An HLS channel whose address has no
  extension (`/play?id=1`, a short link to a playlist, some Samsung TV Plus and Plex lists) used
  to stop with "unsupported container". OpenTV now tries it as HLS, and an address that asks for
  HLS with `type=m3u8` or `output=hls` is opened as HLS straight away. A stream it still can't
  read says so at once, instead of retrying for half a minute. (#43)
- **Raw MPEG-TS from udpxy and rtp2httpd plays.** Multicast TV relayed over HTTP is joined
  mid-stream, and its picture often has no clearly marked starting frame; OpenTV now starts on
  the next complete picture, as VLC does, instead of never showing one. (#34)
- **Recording can be switched off.** Settings → Recording has a new Recording switch. Off, every
  Record button, the Recordings shelf in Library and the "about to switch" banner go away, and
  nothing is booked or started. Nothing is deleted: recordings stay, and scheduled ones wait
  until the switch is turned back on. A booking whose programme ended in the meantime is marked
  as missed rather than started. (#41)
- **Missed bookings are marked as missed.** A scheduled recording whose programme ended while
  OpenTV could not start it no longer runs late into an empty file; it shows as missed.
- **Search by voice.** Search has a microphone button wherever the device has a speech
  recogniser (most Android TV and Google TV boxes, most phones): say a channel or programme and
  the results appear. The Search key on a remote opens Search already listening. (#32)

## 0.14.7

- **Films and episodes open in an external player too.** A film's page has a new "Open in
  external player" button, and holding an episode does the same, so VLC, MX Player and others
  can play on-demand titles as well as live channels. (#86)
- **Search opens a film's page.** Picking a film in search now shows its page, as it does from
  a category, instead of starting it straight away. (#86)
- **Settings → Categories follows Original mode.** With the channel list set to Original,
  Live TV categories are listed under the provider's own names (with prefixes like `UK|`) instead
  of the shortened, merged ones, the same as in Live TV. (#89)
- **Every language is complete.** All 31 translations now cover the whole app, including newer
  screens such as Downloads, Manage categories and the connection checks, which used to appear in
  English. Most of the new text is machine-translated; corrections are welcome on GitHub. (#92)
- **Brazilian Portuguese.** The app is now fully translated into Português (Brasil). Thanks to
  @serajr. (#88)

## 0.14.6

- **Recording works on HLS channels.** Channels sent as HLS, including ones that carry sound
  separately from the picture (German public TV, for example), stopped at once with an empty
  file. They now record properly. (#79)
- **Put your favourites in your own order.** In the guide, hold a favourite channel and choose
  Move up, Move down or Move to top. The order is kept, and the player's channel list follows
  it. (#76)
- **Open Live TV on Favourites.** A new switch in Settings → Display & playback starts Live TV
  on your favourites instead of the first category. (#78)
- **Switched-off categories are no longer downloaded.** Live TV categories you have switched
  off are skipped when a provider syncs, which makes big providers quicker to load. A new
  Manage categories window in the Channel manager lets you tick many on or off at once, with
  search and select all. Thanks to @elsimer-flvs. (#77)

## 0.14.5

- **Sound is back in full-screen playback.** On some devices a channel played with picture but
  no sound. The guide's silent preview and the full-screen player shared one volume control, and
  full screen could be left muted. Full screen now always has sound. (#71)
- **Interface size in finer steps.** Instead of four fixed options, Settings → Display &
  playback now has Smaller and Larger buttons that go from 70% to 130% in steps of 5. If you had
  picked one of the old options, you keep the size you had.
- **Guide size, on its own.** A new control next to it scales just the guide and channel list,
  so a big television can show more channels without the menus shrinking. (#27)

## 0.14.4

- **The player is properly full screen on phones.** The status bar and the navigation line now
  hide while a channel, film or episode is playing, and come back when you leave the player.
  Swipe in from the edge to peek at them. (#67)
- **Small phone screens are tidier.** In settings, the Done button drops onto its own line
  instead of being squeezed beside a long title, and rows of buttons and tabs (Categories,
  Providers, Sync) wrap rather than breaking words letter by letter. With the phone on its side,
  the menu down the left shows its tabs again. (#68)
- **Channel manager works on a phone.** Held upright, it now has a search box, sources and
  categories to swipe through, and the channel list at full width. TVs and tablets keep the
  two-column layout.

## 0.14.3

- **A recording that was cut short no longer gets stuck as "recording".** If OpenTV was closed
  or the device restarted mid-recording, the leftover entry could keep channel previews switched
  off and show "Recording in progress" for good. OpenTV now tidies these up on start: what was
  saved is kept as a finished recording, and an empty one is marked as failed. Stopping a stuck
  recording from the list works too. (#31)

## 0.14.2

- **Protected channels play (JioTV-style playlists).** Playlists that give a channel ClearKey keys
  or a licence server with `#KODIPROP` lines now play, as do the per-channel headers set with
  `#EXTVLCOPT`, `#EXTHTTP` or `url|Header=value` (User-Agent, Referer, cookies). Widevine licence
  servers are passed on too. Recording, downloads, stream tests and external players get the
  same headers. (#13)
- **A channel that won't start can't freeze the player.** If a stream hasn't started after 30
  seconds, OpenTV stops trying and says so, with Try again. DRM failures get a plain message
  instead of an error code.
- **Favourite channels straight from search.** Each search result has a star; tap it (or
  long-press the result) to add or remove the channel from Favourites. (#60)

## 0.14.1

- **A Compact interface size.** Settings → Display & playback → Interface size now has
  **Compact** (92%) between Small and Recommended, for TVs where Small is a step too far. (#27)
- **Better on tablets, foldables and phones with gesture bars.** Content no longer slides under
  the status or navigation bars, the category list stays reachable by touch, and the guide drops
  its preview card when the screen is too narrow for it.
- **Built for Android 16.** OpenTV now targets the latest Android version, as Google requires.
- **Coming to Google Play.** OpenTV is in testing on the Play Store. The Play version has the same
  features but updates through Play instead of the in-app updater, and has no donation links.
  Installs from GitHub keep updating from GitHub as before. Moving between the two needs an
  uninstall first, because Play signs apps with its own key.
- The privacy policy now covers the Play build and lists the speed test server used by
  stream diagnostics.

## 0.14.0

- **Downloads survive a dropped connection and an app restart.** Providers cut long transfers
  part-way all the time; a download now carries on from the byte it reached instead of failing
  and binning what was saved. The same goes for the app being closed or updated mid-download:
  it picks the file up where it stopped, on this device, a USB drive or a NAS. If the provider's
  login was edited after a download was queued, it is fetched with the login as it is now.
- **Use the TV's own keyboard, if you'd rather.** Settings → Display & playback → Typing swaps
  OpenTV's on-screen keyboard for your device's in search and name boxes — the way to other
  alphabets, lower case and voice typing. (#33)
- **Search ignores accents and case in every alphabet.** "pokemon" finds "Pokémon", "orumcek"
  finds "Örümcek", and Turkish dotted and dotless i all match each other. (#33)
- **Text boxes behave with a remote.** Moving through a form no longer opens the keyboard on
  every box: the box you are on is clearly highlighted, OK opens the keyboard, and Back or
  Up/Down closes it and moves on.
- **Back closes the stream stats panel** instead of leaving it stuck over every channel.
- **Choose what each provider brings in, or switch one off.** Settings → Providers now has a
  Provider on/off switch and Channels / Movies / Series buttons for each provider. Left-out
  content disappears from every list and search straight away, keeping favourites and renames for
  when it's turned back on, and isn't downloaded on refresh. (#53)
- **No more dead "Fix" button for background recording.** Google TV devices such as Chromecast
  have no battery optimisation screen to open, so the button did nothing. OpenTV now spots
  that and says so, and stops asking when you start a recording.
- **Audio can be turned off.** The in-player **Audio** picker (live and VOD) now has an **Off**
  entry alongside the stream's audio tracks, for watching with the sound from somewhere else or a
  stream whose audio track is broken. Tuning to another channel brings audio back. (thanks
  @jagjordi)
- **Back from full-screen TV lands on the channel you were watching**, and the guide's preview
  carries on with the same stream instead of reloading it: the guide and the player now share
  one player. Hold OK on a channel for its menu (watch, favourite, external player, record); a
  short OK watches. Settings → Display & playback chooses whether the preview keeps the current
  channel or follows the highlight. (thanks @Datacus1, #6, #8)
- **Favourite from the player.** A star on the control bar adds or removes the channel you're
  watching, every quality of it at once. (thanks @nedarta, #40)
- **Original or merged channel lists, external player, CH+/CH− keys.** Choose whether a playlist
  keeps every channel and name as written or folds quality variants together (merged stays the
  default); play channels in VLC or MX Player by default; CH+/CH− change channel and can be
  swapped; channel up/down wraps round; hold OK on a category in the rail to hide it.
  (thanks @neutr0nslayer, #15)
- **Organise categories, My Views, more control over films.** Hide and reorder Live TV, Movies and
  Shows categories (Settings → Categories); Movies and Shows get a category rail; My Views keeps
  continue-watching and watched titles per profile; films and episodes take external SRT, VTT,
  SSA/ASS and TTML subtitles and offer the next episode; colour themes, interface size and an
  in-app language choice. (thanks @mithunskumar, #42)
- **Catch-up for M3U playlists.** Playlists that describe their archive (catchup, catchup-source,
  Flussonic, Xtream-style) now offer "Watch from start" on finished programmes, timed on the
  provider's own clock. Also: a playback buffer size, a software-decoder option for boxes whose
  hardware decoder misbehaves, a TV / phone interface mode, how many days of guide to keep, and a
  Turn off button in the film player. (thanks @T3lo5, #20, #21)
- **Load an M3U playlist from a file** on the device, for playlists you build yourself or a
  tablet too old to fetch one over HTTPS. (thanks @Keldarne, #18, #28)
- **Provider passwords stay on the device.** Android cloud backup no longer copies the app's
  data, which held provider and NAS logins. (thanks @Amaru221, #39)
- **Focused buttons are easy to see** on every settings screen, even on a projector.
  (thanks @sekmo, #24, #38)
- **A cancelled recording no longer stays stuck as "recording".** (thanks @Datacus1, #7)
- **Live HLS keeps a safer distance from the live edge** and learns, per channel, to sit further
  back after a stall. (thanks @Datacus1, #5)
- **Newer video player (Media3 1.11).** (thanks @Datacus1, #4)

## 0.13.0

- **Portrait mode on phones.** Hold the phone upright and OpenTV now lays itself out for it: a
  top bar with search, profile and settings, the categories as a strip you swipe sideways, a
  channel list with what's on now, and the Live TV / Movies / Shows / Library tabs along the
  bottom. Film and show pages, search, settings and the first-run screens all fit the narrow
  screen. Anything that plays — a channel, a film, an episode — turns the phone to landscape
  for the full screen and turns back when you leave. TVs and tablets are unchanged. (#49)
- **Downloads: choose the copy, see the size, take a whole season.** Download on a film now asks
  first, showing the file's real size and the space free on the device; when your provider lists
  the film in more than one quality (4K, FHD, HD, SD) each copy is offered with its own size, so
  you can take the small one for a phone. A show's page gains **Download season** beside each
  season, with an estimate for the lot. Downloads now run one after another rather than all at
  once, so a season doesn't trip a provider's one-connection limit, and removing a download
  while it is still running stops it. Files are saved exactly as the provider sends them, so
  audio and subtitle tracks inside the file keep working offline. (#50)
- **Downloads go where your recordings go — this device, a USB drive or a NAS.** The download
  box now says where the file will be saved and how much room that place has (a network share
  and a USB drive report their own free space), and selecting it opens the storage setting to
  change it. Each episode on a show's page shows whether it is downloaded or on its way, and
  Download season only counts and fetches the ones you don't have yet.
- **Open a search from outside the app.** `opentv://search?q=…` opens OpenTV's search with the
  words already filled in, which lets a voice-search helper (or any launcher or automation app)
  send "search for …" straight to it. (#48)

## 0.12.0

- **Playback diagnostics: find out why it buffers, and get moved to a stream that doesn't.**
  Every channel you watch is now measured in the background — how long it took to start, how often
  it buffered, how often the provider dropped the connection, whether the picture jumped back and
  replayed, whether the stream arrived with pieces missing. **Settings → Playback diagnostics**
  turns that into plain answers: a neutral internet speed test, a response test of each provider's
  server, a per-provider scorecard, and a verdict that says whose side the problem is on ("your
  internet is fine — this provider is not keeping up"). **Test every copy** downloads a few
  seconds of each copy of a channel across all your providers and ranks them. A **VPN
  comparison** puts the same measurements side by side with your VPN off and on, so you can see
  whether your ISP is throttling the provider (OpenTV does not include a VPN; it measures yours).
  In the player, a **Stats** button shows the live numbers, and when a stream keeps buffering
  OpenTV offers — or, if you turn it on, automatically switches to — the copy of that channel
  with the best record on this device. Everything stays on the device; nothing is uploaded.
- **Optimise streams: open the copy of each channel that actually plays.** Providers carry the
  same channel several times (4K, FHD, HD, SD), often on servers of very different strength.
  **Settings → Playback diagnostics → Optimise streams** tests each copy for a few seconds —
  your favourites, the categories you choose, or everything — and from then on a channel opens on
  the best quality that keeps up, passing over copies that buffer or do not open. It tests one
  stream at a time and pauses whenever you watch or record, so it can also **run every night at
  3 am**. The screen lists every channel that now opens differently and why; **Use the results**
  turns it all off again. What you watch feeds the same record, and the buffering rescue uses it
  to pick a copy that has been measured rather than guessed at.
- **Fix my streams: one button, one answer.** At the top of Playback diagnostics, one press tests
  your internet, each provider's server and every copy of the channels you watch most, moves each
  of those channels onto the copy that plays best, and finishes with a single sentence saying what
  it found and whose side any problem is on.
- **A score out of 100 beside every channel that has been tested or watched.** It is how much
  faster the stream arrives here than it needs to: 80 and over (green) plays with room to spare,
  50–79 (amber) may buffer, under 50 (red) struggles. No score means the channel has not been
  measured yet. Each copy in Playback diagnostics carries the same score.
- **Buffering rescue is now on by default, and you can undo it.** When a channel keeps buffering
  OpenTV moves you to a steadier copy on its own and says so; press OK within ten seconds to go
  straight back. Turn it off under *When a stream struggles* to be asked first instead.
- **OpenTV learns when a copy is weak.** Measurements are now also kept by time of day (morning,
  afternoon, evening, night), so a copy that is fine at lunchtime but falls over on a busy
  evening is passed over in the evening and still used at lunchtime.
- **Weekly provider report card.** Each provider gets a letter, A to E, for the week's actual
  viewing — buffering per hour, how fast channels start, dropped connections — next to how it did
  the week before.
- **Test every copy of any channel, not just the last one you watched.** The copy test now starts
  on the channel you watch most, and **Choose a different channel** searches for any other by
  name. The copy marked **Best** is the highest quality that arrives with room to spare; it used
  to be whichever had the most headroom, which was always the SD one.
- **The speed test now shows what your connection can play.** Under the result is a bar for SD,
  HD, Full HD and 4K: a full green bar means that quality should stream perfectly, amber means it
  fits but may buffer when the connection is shared, red means too slow. The bars climb live
  while the test runs.
- The speed test's response time and jitter are now measured as plain network round trips. They
  used to include the test server's own thinking time, which made a good connection look
  "unsteady".
- The stats overlay no longer says "Unsteady" for the second or two a channel takes to start; it
  says "Starting…" until there is a picture to judge.
- **A channel banner when you zap, and full programme detail on Info.** Changing channel now
  flashes a compact banner — channel number, logo, name, what's on with its times and a progress
  bar, and what's next. It appears the instant you press the key, before the picture loads and
  even if the stream fails, so you can keep zapping without waiting for each channel to come up.
  Press **Info** (or the Info button on the player bar, for remotes without one) to expand it into
  the full synopsis, series/episode and genre. Channel surfing is also debounced now, so holding
  channel-up only opens the channel you settle on instead of starting a stream for every one you
  pass through.
- **Download films and shows for offline viewing, in a new Library.** Open a film or episode and
  choose **Download** — it saves to your recording storage (internal, USB or NAS) and appears in the
  new **Library** tab, which brings your downloaded **Films** (grouped by genre), **TV Shows**
  (grouped by series) and your **Recordings** together in one place — each with artwork, year, genre
  and download date. Downloads run in the background with a progress bar, keep their resume point,
  and the poster is saved too so the Library looks right even fully offline.
- **Smoother NAS playback.** Recordings and downloads stored on a NAS now reuse a single SMB
  connection while you watch, instead of reconnecting on every seek — fixing the constant buffering
  that random-access seeking a movie over the network used to cause.

## 0.11.10

- **Fire TV: app row fix, take two.** v0.11.9 replaced the placeholder artwork but the stick still
  wouldn't list OpenTV. Fire OS reads a sideloaded app's launcher icon straight out of the APK by
  path, and it only looks in `res/drawable…` folders (a known Fire OS 7/8 quirk that leaves apps
  with icons under `res/mipmap…` broken or missing). The icon now lives in `drawable-*dpi` and is
  referenced as `@drawable/ic_launcher`, and the release build keeps real resource paths instead
  of aapt2-shortened ones, so the stick can find it. After updating, uninstall OpenTV, restart the
  stick and install it again from Downloader so the launcher re-reads the APK.

## 0.11.9

- **OpenTV now shows up on the TV home screen.** The app was built with a placeholder vector
  banner and an adaptive-only (XML) launcher icon, which the Fire TV and Google TV launchers
  either rendered as a blank dark tile with no name on it or failed to render at all, so a
  sideloaded install only appeared under Settings → Applications. The APK now ships a proper
  320×180 **banner with the OpenTV wordmark** (Google TV / Android TV home screen) and plain
  **PNG launcher icons at every density** (Fire TV app row, phones), which is what both
  launchers expect. Install the update and the OpenTV tile appears in the apps row — on the
  new Fire TV layout it lands at the end of the row, so hold Select → Move to bring it forward.

## 0.11.8

- **Edit a saved provider.** Settings → Providers now has an **Edit** button on each provider, so you
  can fix a server address, password, MAC or name in place instead of removing and re-adding it —
  your favourites, hidden channels and per-provider settings are kept.
- **Stalker portals: fewer dropped sessions.** A portal that occasionally rejected a call
  mid-session (channels loading only "sometimes") now gets one automatic re-handshake and retry, so
  an intermittent refusal becomes a silent re-auth rather than an empty channel list or a channel
  that won't tune.
- **Player controls stay clear of the system bar off-TV.** On phones and tablets the bottom control
  bar (subtitles, audio, quality, aspect ratio) could be drawn under the navigation bar and cut off;
  it's now inset above it. No change on Android TV.

## 0.11.7

- **Stalker portals: closer to a real box.** Building on v0.11.6, OpenTV now sends the rest of the
  identity a real MAG set-top box presents at login — the auth token in the session cookie (not just
  the header), a hardware-version hash, a timestamp and the box's API signature — and it probes a
  couple more portal paths. Some Ministra/Stalker panels only return the channel list when they see
  all of this, so lines that connected but showed no channels have a better chance of loading. If a
  portal still comes up empty, please open an issue and say which panel software it runs.

## 0.11.6

- **Stalker portals: full set-top-box identity.** OpenTV now authenticates to Stalker/Ministra
  portals the way a real MAG box does — sending the device serial, `device_id`, a signature and a
  metrics blob derived from your MAC, instead of the MAC on its own. Many portals won't hand over
  the channel list or stream links to a box that only presents a MAC, which is why some lines that
  worked in other apps came up empty in OpenTV. This lets those portals authorise OpenTV. If a
  portal still fails, please open an issue and say which one — it helps a lot.

## 0.11.5

- **Add a provider from your phone or laptop.** The "Manage on phone or laptop" web page now has an
  **Add a provider** section — pick Xtream, M3U or Stalker portal, fill it in with a real keyboard,
  then Test and Add. Channels load straight onto the TV, so you never have to type a server address
  or a MAC on the remote again.
- **Fixed the "camera won't scan it?" web address.** The manage screen was printing that link without
  its access token, so typing it into a browser hit a dead "Not found". It now shows the full working
  URL, and the token is short enough to type.


## 0.11.4

The big DVR release. Recordings behave like Sky Q, you can record straight to a NAS, watch a
recording while it's still taping, and the whole interface now speaks 30 languages.

### Recording & DVR

- **Watch a recording while it's still recording.** Start playing something the moment it begins
  taping — OpenTV reads the growing file straight off disk, so it costs **zero extra connections**
  to your provider. On a single-stream account that's the difference between "wait until it's
  finished" and "watch now". Fast-forward and rewind work within whatever's been taped so far.
- **Record straight to a NAS.** Point recordings at a network share over SMB (Settings →
  Recordings → NAS, or set it up from the phone/laptop web manager) so a cheap box isn't boxed in
  by its own storage — and every OpenTV in the house can reach the same recordings.
- **Single-connection auto-switch.** On a one-stream provider, if a recording is due to start on
  another channel, OpenTV moves the screen onto that recording as it begins — with a **30-second
  warning** first and a *Keep watching* button if you'd rather not. No more "why did my live stream
  just cut out?" (Recordings → Recording behaviour → *Auto-switch when recording starts*.)
- **Clash handling with multi-provider fallback.** Book two overlapping recordings and, if more
  than one of your providers carries that channel, OpenTV records each from a **different provider**
  so neither is cut. On a single provider it flags the clash instead.
- **Recording padding.** Start each recording a minute early and run a few minutes past the listed
  end, so a late kick-off or an overrun isn't clipped. Adjustable per side.
- **Series links show the next episode.** A series link now tells you exactly when it next records.
- **Storage readout.** See how much space recordings use and how much is left.

### Live TV

- **Pause & rewind live TV** *(experimental, opt-in).* Holds the last couple of minutes so you can
  pause and jump back. Off by default — it uses more memory.

### Languages

- **30 languages.** The whole interface is translated into Spanish, French, German, Italian,
  Portuguese, Dutch, Polish, Russian, Turkish, Arabic, Simplified Chinese, Japanese, Korean, Hindi,
  Swedish, Danish, Finnish, Norwegian, Czech, Greek, Romanian, Hungarian, Ukrainian, Indonesian,
  Thai, Vietnamese, Bulgarian, Slovak, Croatian and Persian. Settings → Language (each listed in
  its own name), or leave it on *System* to follow your device.

### Fixes & polish

- Smoother watch-while-recording, especially from a NAS: playback now keeps a buffer behind the
  live edge so a network share doesn't stutter at the write head.
- Back never lands you on a stray live channel or drops you out by accident — coming back from a
  recording returns to your recordings, and Back on the home screen asks before it exits.
- Password fields are masked, with a show/hide toggle.
- Recording stability: NAS write timeouts and reconnect handling, so a quiet network doesn't
  silently freeze a capture.

### Notes

- Everything stays on your device — provider logins never leave the box.
- Free and open source (GPL-3.0): https://github.com/opentvproject/opentv


## 0.10.0

- **Movies & Shows, redesigned.** A Plex-style layout with big artwork, cast & director, "more with
  this cast" rows, and cleaned-up titles (no more "NF -" / "(KR)" junk). Optional: add your own free
  TMDB key in Settings → Metadata and OpenTV fills in any posters, backdrops, cast or synopses your
  provider left blank — the key stays on your device.
- **No more stuck "Loading movies & shows".** The movies/series catalogue is cached, so it loads
  instantly on later launches instead of re-downloading every time — and the live preview no longer
  stutters while it loads.
- **Record to a USB / external drive.** Settings → Recordings → USB, pick a folder on a plugged-in
  drive, and recordings write straight there (no storage permission needed) and play back in-app.
- **Recordings screen overhaul.** Scheduled recordings show *when* they'll record and sit in their
  own "Scheduled" section; failed ones have a **Retry**; each is tagged to a profile; and bookings
  re-arm on every launch so a force-stop or app update can't quietly drop them.

## 0.9.0

- **Manage your channels from a phone or laptop.** A new "Manage on phone or laptop" screen in
  Settings shows a QR code and a link — open it on any device on your wifi and you get a proper web
  page to browse, **rename**, hide, favourite and **reorder** channels with a real keyboard and
  mouse. Changes apply to the TV instantly. Local-only: the TV is the server, nothing touches a
  cloud.
- **Recording keeps going when you leave the app or the box sleeps.** OpenTV can now ask Android to
  exempt it from battery optimisation (Settings → Recording → "Recording in the background"), which
  is what keeps recordings running in standby and when you switch away — swiping OpenTV out of
  recents no longer stops a recording either.
- **Rename channels.** Give a channel your own name; it sticks and survives a guide refresh (from
  the web manager for now).
- **Tidier update notes.** The "update available" prompt shows a clean summary of what's new instead
  of build metadata.

## 0.8.0

- **No more endless "Loading channels".** If a provider fails to load or comes back empty (a wrong
  login, a dead server), the guide now shows a clear error with **Retry** and **Provider setup**
  buttons instead of spinning forever.
- **Set up on a phone without the QR dance.** Installing on a phone now shows the login form
  directly so you can type your details in; the QR code is only offered on a TV, where typing is the
  painful part.
- **Paste into the setup fields.** The URL, username and password fields — and the on-screen
  keyboard — now have a **Paste** button, so a copied Xtream line drops straight in.
- **MPEG-TS or HLS, your choice.** Each Xtream provider now has a **Stream format** toggle. If your
  panel only serves `.ts` and channels wouldn't play, switch to MPEG-TS and they will. Defaults to
  HLS, so nothing changes unless you need it.
- **Parental controls scrolls.** The hidden-categories list is reachable to the bottom now, however
  many categories your provider has.
- **A real Channel Manager.** Settings → Channels is now a browsable, two-pane manager: pick a
  category on the left, see its channels on the right, hide or favourite each one — including
  hidden channels so you can bring them back. With more than one provider, a **source filter** keeps
  them separate instead of merged into one list.

## 0.3.0

- **Profiles.** Add local profiles (just a name — no accounts) from the person icon in the top
  menu, and switch between them. Each profile keeps its own resume points and watched state, so
  your half-watched film doesn't show as watched on someone else's profile. Existing resume points
  become the default "Me" profile's — nothing is lost.
- **Continue Watching.** Movies and Shows now open with a "Continue watching" shelf for the active
  profile — pick up your last film or episode where you left off, with a progress bar on each.
- **Local sync (no servers).** Settings → Sync copies your continue-watching between two OpenTV
  devices over your own wifi: one device shares behind a six-digit code, the other receives. It's
  local-only — nothing leaves the house — the household answer to the cloud sync that died with
  Viewella.

- **Proper player controls.** A single control bar slides up from the bottom with play/pause,
  rewind/forward (where the stream allows it), and pickers for **subtitles, audio track, quality
  and aspect ratio**. It hides after a few seconds and any remote button brings it back —
  nothing is ever left painted permanently over the picture.
- **Captions that actually show.** Subtitles are now chosen from the real tracks in the stream
  (and can be turned off), instead of a blind on/off that often left the renderer enabled but
  nothing on screen. Audio-track switching works the same way for multi-language streams.
- **Page through the guide.** Earlier / Now / Later buttons above the guide move the timeline
  forward and back, so you can see what's on later this evening with a remote.
- **Live preview in the guide.** The highlighted channel now plays, muted, inside the preview
  pane. It uses a single player that stops the instant you go full-screen or leave the guide —
  no second decoder — and it can be turned off in Display & playback for older boxes.
- **Channel manager.** Settings → Channels: search for a channel and hide it from the guide (or
  favourite it). Hidden channels drop out of Live TV and search but stay here, greyed, so you can
  bring them back. Hiding covers every quality variant of a channel at once.
- **Parental controls.** Set a 4-digit PIN and mark categories as hidden — they drop out of the
  guide, All channels and search until you unlock them (and with a PIN set, the parental screen
  itself is locked). In Settings → Parental controls.
- **Unified search with an on-screen keyboard.** Search now has its own screen with a d-pad
  keyboard (no more "type on your phone") and covers **channels, movies and shows** together, with
  live results as you type. Reachable from the top menu.
- **Loading indicators for Movies and Shows.** Both now show a spinner while the catalogue is
  syncing instead of a premature "nothing here".
- **Settings and Search in the top menu.** Both now live top-right, next to Live TV / Movies /
  Shows, instead of being buried behind the guide's icons.
- **A single Settings screen.** One Settings hub — Providers (add / remove / re-test sources), TV
  guide, Display & playback, Parental controls, and About (version, a manual update check,
  licence and links).
- **Dark / light / follow-system.** A new appearance setting. TV still defaults to dark; pick
  Dark or Light to force it on any device.
- **Quality picker only when there's a choice.** No more "Quality: Standard" on single-quality
  channels; the picker appears only when a channel actually has multiple qualities.
- New **Display & playback** settings screen (the sliders icon in the guide).

## 0.2.0

- **Guide detail pane** — highlighting a channel now shows its logo, what's on now with
  start/end times and a live progress bar, a synopsis when the guide carries one, and what's
  on next. Press to watch full-screen.
- **Live progress fill** on the current programme in the guide grid, and a focus highlight on
  the highlighted channel.
- **Fix: never asks for your provider again.** A cold launch could briefly decide "first run"
  before your saved sources had loaded and drop you on the setup screen — it now waits for the
  sources to load before deciding what to show.
- **Fix: no second video decoder on the guide**, which was locking up low-end boxes (a
  Chromecast could freeze). The detail pane is logo + guide info; the one decoder lives
  full-screen.

## 0.1.0

First public release.

- Xtream Codes and M3U/M3U8 sources
- Streaming XMLTV guide parsing with incremental, non-destructive sync
- Live TV playback on Media3/ExoPlayer with IPTV-tuned retry behaviour
- Movies and series catalogue
- Favourites, categories, search
- In-app self-update for sideloaded installs
- Single APK for Android TV, Fire TV, phones and tablets

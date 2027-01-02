/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupException
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupManager
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Reminder
import app.opentv.data.model.SeriesRule
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.model.StremioAddon
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.multiview.MultiviewSnapshot
import app.opentv.multiview.MultiviewStore
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A backup written on one install and restored on a fresh one, through real (in-memory)
 * databases: the channel choices, reminders, recurring recordings, saved multiviews, guides and
 * settings come back attached to the same provider channels even though every local id is different.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BackupRoundTripTest {

    private val now = 1_800_000_000_000L
    private val hour = 60L * 60L * 1000L
    private lateinit var settings: AppSettings
    private lateinit var multiviews: MultiviewStore
    private lateinit var pendingDir: File
    private val opened = mutableListOf<OpenTvDatabase>()
    private val armed = mutableListOf<Reminder>()
    private var rescans = 0

    @Before
    fun setUp() {
        settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        multiviews = MultiviewStore.get(ApplicationProvider.getApplicationContext())
        pendingDir = createTempDirectory()
    }

    @After
    fun tearDown() {
        forgetDevice()
        opened.forEach { it.close() }
        pendingDir.deleteRecursively()
    }

    /** What a fresh install would not have: this device's settings, order and saved multiviews. */
    private fun forgetDevice() {
        settings.writeRawPreferences(
            mapOf(ZAP to null, TMDB to null, OFF_CATS to null, TIMESHIFT to null, FRAME_RATE to null),
        )
        settings.setFavouriteOrder(emptyList())
        multiviews.saved.value.forEach { multiviews.delete(it.name) }
    }

    private fun createTempDirectory(): File = File.createTempFile("backup", "").also { it.delete(); it.mkdirs() }

    private fun newDb(): OpenTvDatabase = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        OpenTvDatabase::class.java,
    ).allowMainThreadQueries().build().also { opened += it }

    private fun epg(db: OpenTvDatabase): EpgRepository {
        val http = OkHttpClient()
        return EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(),
            channelDao = db.channels(), sourceDao = db.sources(), api = XtreamApi(http), http = http,
            settings = settings,
        )
    }

    private fun manager(
        db: OpenTvDatabase,
        copy: suspend (Source, List<Channel>) -> Unit = { _, _ -> },
        sync: suspend (Source) -> Unit = {},
    ) = BackupManager(
        db = db,
        settings = settings,
        epg = epg(db),
        pendingFile = File(pendingDir, "pending-${opened.size}.json"),
        syncCatalogue = sync,
        restoreChannels = copy,
        armReminder = { armed += it },
        multiviews = multiviews,
        onRulesRestored = { rescans++ },
    )

    private fun channel(sourceId: Long, stream: String) = Channel(
        sourceId = sourceId, streamId = stream, name = stream, displayName = stream, groupKey = stream,
        categoryId = "cat", logoUrl = null, epgChannelId = null, number = null,
        streamUrl = "http://example.invalid/live/$stream",
    )

    /** What a provider's channel download does: write its channels and mark the list loaded. */
    private suspend fun loadChannels(db: OpenTvDatabase, sourceId: Long, vararg streams: String) {
        db.channels().upsertAll(streams.map { channel(sourceId, it) })
        db.sources().markCatalogSynced(sourceId, now)
    }

    /**
     * Device A: a provider, three channels with choices on them, a reminder, a series link and a
     * daily time slot, a saved multiview, a guide and settings.
     */
    private suspend fun setUpDeviceA(db: OpenTvDatabase): Long {
        val sourceId = db.sources().insert(
            Source(
                name = "Test provider", kind = SourceKind.XTREAM, url = "http://panel.example.invalid:8080",
                username = "test-user", password = "test-pass",
            ),
        )
        loadChannels(db, sourceId, "s1", "s2", "s3")
        val c = { s: String -> runBlocking { db.channels().bySourceStream(sourceId, s)!! } }
        db.channels().setFavourite(c("s1").id, true)
        db.channels().setHidden(c("s2").id, true)
        db.channels().setCustomName(c("s3").id, "My channel")
        db.channels().setEpgOverride(c("s3").id, "guide.three")
        settings.setFavouriteOrder(listOf(c("s1").id))
        db.reminders().insert(
            Reminder(
                channelId = c("s3").id, channelName = "My channel", title = "The film",
                startUtcMillis = now + hour, endUtcMillis = now + 2 * hour,
            ),
        )
        db.seriesRules().insert(
            SeriesRule(channelId = c("s1").id, channelName = "s1", titleKey = "thenews", title = "The News"),
        )
        db.seriesRules().insert(
            SeriesRule(
                channelId = c("s2").id, channelName = "s2", titleKey = "", title = "18:00 slot",
                slotStartMinute = 18 * 60, slotDurationMinutes = 30, slotDays = 0b111_1111,
            ),
        )
        multiviews.save(
            "Sport",
            MultiviewSnapshot(
                layout = "PIP_LARGE", channelIds = listOf(c("s3").id, c("s1").id), focused = 1, corner = "BOTTOM_LEFT",
                position = app.opentv.multiview.InsetPosition(0.17f, 1f), pair = "STACKED",
            ).toState(),
        )
        epg(db).addCustomFeed("Extra", "http://guide.example.invalid/extra.xml", sourceId)
        settings.writeRawPreferences(
            mapOf(
                ZAP to 150, TMDB to "test-tmdb-key", OFF_CATS to setOf("$sourceId|sports", "999|gone"),
                TIMESHIFT to 45, FRAME_RATE to true,
            ),
        )
        return sourceId
    }

    /** A fresh install that already has some other provider, so local ids differ from device A's. */
    private suspend fun newDeviceB(): OpenTvDatabase = newDb().also {
        it.sources().insert(Source(name = "Other", kind = SourceKind.M3U, url = "http://other.invalid/a.m3u"))
    }

    private suspend fun OpenTvDatabase.restored(): Source =
        sources().observeAll().first().single { it.name == "Test provider" }

    @Test
    fun `with logins, everything comes back on the new install`() = runBlocking<Unit> {
        val a = newDb()
        setUpDeviceA(a)
        val text = BackupCodec.encode(manager(a).export(includeCredentials = true, nowMillis = now))
        val file = BackupCodec.decode(text)
        assertThat(file.includesCredentials).isTrue()

        assertThat(file.recordingRules).hasSize(2)
        assertThat(file.multiviews.single().channels.map { it.streamId }).containsExactly("s3", "s1").inOrder()

        // Forget this device's settings, as a fresh install would not have them.
        forgetDevice()

        val b = newDeviceB()
        val report = manager(b) { source -> loadChannels(b, source.id, "s1", "s2", "s3") }.restore(file, now)

        val source = b.restored()
        assertThat(source.id).isNotEqualTo(a.restored().id)
        assertThat(source.username).isEqualTo("test-user")
        assertThat(source.password).isEqualTo("test-pass")
        assertThat(report.providersAdded).isEqualTo(1)
        assertThat(report.providersNeedingLogin).isEmpty()
        assertThat(report.waiting).isEqualTo(0)

        val s1 = b.channels().bySourceStream(source.id, "s1")!!
        val s2 = b.channels().bySourceStream(source.id, "s2")!!
        val s3 = b.channels().bySourceStream(source.id, "s3")!!
        assertThat(s1.favourite).isTrue()
        assertThat(s2.hidden).isTrue()
        assertThat(s3.customName).isEqualTo("My channel")
        assertThat(s3.epgOverrideId).isEqualTo("guide.three")
        assertThat(settings.favouriteOrder.value).containsExactly(s1.id)

        val reminder = b.reminders().upcoming(now).single()
        assertThat(reminder.channelId).isEqualTo(s3.id)
        assertThat(armed.single().id).isEqualTo(reminder.id)

        val rules = b.seriesRules().observeAll().first()
        assertThat(report.recordingRulesRestored).isEqualTo(2)
        assertThat(rescans).isEqualTo(1)
        val link = rules.single { it.slotStartMinute == null }
        assertThat(link.channelId).isEqualTo(s1.id)
        assertThat(link.titleKey).isEqualTo("thenews")
        val slot = rules.single { it.slotStartMinute != null }
        assertThat(slot.channelId).isEqualTo(s2.id)
        assertThat(slot.slotStartMinute).isEqualTo(18 * 60)
        assertThat(slot.slotDurationMinutes).isEqualTo(30)
        assertThat(slot.slotDays).isEqualTo(0b111_1111)

        assertThat(report.multiviewsRestored).isEqualTo(1)
        val sport = multiviews.saved.value.single()
        assertThat(sport.name).isEqualTo("Sport")
        assertThat(sport.snapshot.channelIds).containsExactly(s3.id, s1.id).inOrder()
        assertThat(sport.snapshot.focused).isEqualTo(1)
        assertThat(sport.snapshot.layout).isEqualTo("PIP_LARGE")
        assertThat(sport.snapshot.position).isEqualTo(app.opentv.multiview.InsetPosition(0.17f, 1f))
        assertThat(sport.snapshot.corner).isEqualTo("BOTTOM_LEFT")
        assertThat(sport.snapshot.pair).isEqualTo("STACKED")

        val feed = b.epgFeeds().byUrl("http://guide.example.invalid/extra.xml")!!
        assertThat(feed.providerSourceId).isEqualTo(source.id)

        val prefs = settings.rawPreferences()
        assertThat(prefs[ZAP]).isEqualTo(150)
        assertThat(prefs[TMDB]).isEqualTo("test-tmdb-key")
        // Renumbered to the new provider id; the entry for a provider not in the backup is dropped.
        assertThat(prefs[OFF_CATS]).isEqualTo(setOf("${source.id}|sports"))
        // Timeshift length and frame-rate matching are the viewer's choices, so they travel too.
        assertThat(prefs[TIMESHIFT]).isEqualTo(45)
        assertThat(prefs[FRAME_RATE]).isEqualTo(true)
    }

    @Test
    fun `without logins, nothing secret is written and choices wait for the login`() = runBlocking<Unit> {
        val a = newDb()
        setUpDeviceA(a)
        val file = manager(a).export(includeCredentials = false, nowMillis = now)
        val text = BackupCodec.encode(file)
        assertThat(text).doesNotContain("test-user")
        assertThat(text).doesNotContain("test-pass")
        assertThat(text).doesNotContain("test-tmdb-key")

        forgetDevice()
        val b = newDeviceB()
        var synced = 0
        val restorer = manager(b) { synced++ }
        val report = restorer.restore(BackupCodec.decode(text), now)
        assertThat(synced).isEqualTo(0)
        assertThat(report.providersNeedingLogin).containsExactly("Test provider")
        assertThat(report.waiting).isEqualTo(3)
        assertThat(restorer.hasPending()).isTrue()

        // The viewer types the login in; the next background sync loads the channels.
        val source = b.restored()
        assertThat(source.enabled).isFalse()
        b.sources().insert(source.copy(username = "test-user", password = "test-pass", enabled = true))
        loadChannels(b, source.id, "s1", "s2", "s3")
        // Three channels, the reminder, two recurring recordings and the multiview.
        assertThat(restorer.applyPending(now)).isEqualTo(7)
        assertThat(restorer.hasPending()).isFalse()
        assertThat(b.seriesRules().observeAll().first()).hasSize(2)
        assertThat(multiviews.saved.value.single().snapshot.channelIds).containsExactly(
            b.channels().bySourceStream(source.id, "s3")!!.id,
            b.channels().bySourceStream(source.id, "s1")!!.id,
        ).inOrder()
        assertThat(b.channels().bySourceStream(source.id, "s1")!!.favourite).isTrue()
        assertThat(b.channels().bySourceStream(source.id, "s3")!!.customName).isEqualTo("My channel")
    }

    /** The address of an add-on that was set up for a paid account holds the key of that account. */
    @Test
    fun `without logins, add-ons only come along if their address says nothing about their user`() = runBlocking<Unit> {
        val plain = StremioAddon("https://plain.example/manifest.json", "Plain")
        val others = listOf(
            StremioAddon("https://debrid.example/key-in-the-path/manifest.json", "Debrid"),
            StremioAddon("https://token.example/manifest.json?token=key-in-the-query", "Token"),
            StremioAddon("https://user:key-of-the-user@login.example/manifest.json", "Login"),
        )
        try {
            (others + plain).forEach(settings::addStremioAddon)
            val without = BackupCodec.encode(manager(newDb()).export(includeCredentials = false, nowMillis = now))
            assertThat(without).contains("plain.example")
            for (word in listOf("debrid.example", "token.example", "login.example", "key-")) assertThat(without).doesNotContain(word)

            val with = BackupCodec.encode(manager(newDb()).export(includeCredentials = true, nowMillis = now))
            for (word in listOf("plain.example", "key-in-the-path", "key-in-the-query", "key-of-the-user")) assertThat(with).contains(word)
        } finally {
            (others + plain).forEach { settings.removeStremioAddon(it.manifestUrl) }
        }
    }

    @Test
    fun `restoring onto an install that already has the provider reuses it`() = runBlocking<Unit> {
        val a = newDb()
        val sourceId = setUpDeviceA(a)
        val file = manager(a).export(includeCredentials = true, nowMillis = now)
        // Restore onto the same install: nothing is duplicated.
        val report = manager(a).restore(file, now)
        assertThat(report.providersAdded).isEqualTo(0)
        assertThat(report.providersReused).isEqualTo(1)
        assertThat(a.sources().enabled().map { it.id }).contains(sourceId)
        assertThat(a.reminders().upcoming(now)).hasSize(1)
        assertThat(a.seriesRules().observeAll().first()).hasSize(2)
        assertThat(report.recordingRulesRestored).isEqualTo(0)
        assertThat(multiviews.saved.value).hasSize(1)
        assertThat(report.multiviewsRestored).isEqualTo(0)
    }

    @Test
    fun `addresses lose their logins when logins are left out`() {
        assertThat(BackupCodec.serverOnly("http://u:p@host.invalid:8080/get.php?username=u&password=p"))
            .isEqualTo("http://host.invalid:8080")
        assertThat(BackupCodec.stripUserInfo("https://u:p@host.invalid/portal/c/"))
            .isEqualTo("https://host.invalid/portal/c/")
        assertThat(BackupCodec.stripUserInfo("http://host.invalid/c/")).isEqualTo("http://host.invalid/c/")
        val m3u = Source(
            name = "List", kind = SourceKind.M3U,
            url = "http://host.invalid/get.php?username=u&password=p&type=m3u_plus",
        )
        val out = BackupCodec.exportSource(m3u, includeCredentials = false)
        assertThat(out.url).isEqualTo("http://host.invalid")
        assertThat(out.credentialsOmitted).isTrue()
        assertThat(BackupCodec.restoreSource(out).enabled).isFalse()
    }

    @Test
    fun `a public playlist keeps its whole address without logins`() {
        // The #120 case: a GitHub-hosted list and a free guide came back as bare servers.
        val m3u = Source(
            name = "SK CZ", kind = SourceKind.M3U,
            url = "https://raw.githubusercontent.com/someone/sk-cz-iptv/main/sk_cz_iptv.m3u",
            epgUrl = "https://epg.example.invalid/free/centraleurope.xml.gz",
        )
        val out = BackupCodec.exportSource(m3u, includeCredentials = false)
        assertThat(out.url).isEqualTo(m3u.url)
        assertThat(out.epgUrl).isEqualTo(m3u.epgUrl)
        assertThat(out.credentialsOmitted).isFalse()
        val back = BackupCodec.restoreSource(out)
        assertThat(back.enabled).isTrue()
        assertThat(back.url).isEqualTo(m3u.url)
    }

    @Test
    fun `a public playlist's channels come back from the backup when its site is down`() = runBlocking<Unit> {
        // #129: the playlist's own address is offline on the new device.
        val a = newDb()
        val free = a.sources().insert(
            Source(name = "Free list", kind = SourceKind.M3U, url = "https://lists.example.invalid/free/uk.m3u"),
        )
        val paid = a.sources().insert(
            Source(name = "Paid", kind = SourceKind.M3U, url = "http://host.invalid:8080/get.php?username=u&password=p"),
        )
        loadChannels(a, free, "f1", "f2")
        loadChannels(a, paid, "p1")
        a.channels().setFavourite(a.channels().bySourceStream(free, "f2")!!.id, true)

        val file = BackupCodec.decode(BackupCodec.encode(manager(a).export(includeCredentials = false, nowMillis = now)))
        assertThat(file.sources.first { it.name == "Free list" }.streams.map { it.streamId }).containsExactly("f1", "f2").inOrder()
        // A provider's channel addresses carry the account: not without logins.
        assertThat(file.sources.first { it.name == "Paid" }.streams).isEmpty()
        assertThat(BackupCodec.encode(file)).doesNotContain("/live/p1")

        forgetDevice()
        val b = newDeviceB()
        val copied = ArrayList<String>()
        // The download fails (does nothing); the copy is stored the way a download would be.
        val report = manager(b, copy = { source, channels ->
            copied += source.name
            assertThat(channels.all { it.sourceId == source.id }).isTrue()
            b.channels().upsertAll(channels)
            b.sources().markCatalogSynced(source.id, now)
        }).restore(file, now)

        assertThat(copied).containsExactly("Free list")
        assertThat(report.providersFromCopy).containsExactly("Free list")
        val restored = b.sources().observeAll().first().first { it.name == "Free list" }
        val f2 = b.channels().bySourceStream(restored.id, "f2")!!
        assertThat(f2.streamUrl).isEqualTo("http://example.invalid/live/f2")
        assertThat(f2.favourite).isTrue()
    }

    @Test
    fun `without logins, nothing of what is in a playlist file is written`() = runBlocking<Unit> {
        // Most of them were downloaded from a provider: the account is in the address of every channel, and in the file's name.
        val files = mapOf(
            "Copied over" to "file:///storage/emulated/0/Android/data/app.opentv/files/tv_channels_ann_plus.m3u",
            "Chosen" to "content://files.example/document/7#tv_channels_ann_plus.m3u",
        )
        val a = newDb()
        for ((name, address) in files) {
            loadChannels(a, a.sources().insert(Source(name = name, kind = SourceKind.M3U, url = address)), "$name-1")
        }

        val file = BackupCodec.decode(BackupCodec.encode(manager(a).export(includeCredentials = false, nowMillis = now)))
        assertThat(file.sources.flatMap { it.streams }).isEmpty()
        assertThat(BackupCodec.encode(file)).doesNotContain("ann_plus")
        // Back onto the same device, they are the ones that are there.
        assertThat(manager(a).restore(file, now).providersReused).isEqualTo(2)

        // On another they wait until somebody chooses the file again.
        val b = newDeviceB()
        assertThat(manager(b).restore(file, now).providersNeedingLogin).containsExactlyElementsIn(files.keys)
        for (back in b.sources().observeAll().first().filter { it.name in files }) {
            assertThat(back.enabled).isFalse()
            assertThat(BackupCodec.hasLogin(back.copy(name = "Renamed"))).isFalse()
            assertThat(BackupCodec.hasLogin(back.copy(url = files.getValue(back.name)))).isTrue()
        }

        // With logins, all of it is there.
        val whole = manager(a).export(includeCredentials = true, nowMillis = now)
        assertThat(whole.sources.map { it.url }).containsExactlyElementsIn(files.values)
        assertThat(whole.sources.flatMap { it.streams }.map { it.streamId }).containsExactly("Copied over-1", "Chosen-1")
    }

    @Test
    fun `a playlist from the web keeps its channels to itself when they hold a login`() = runBlocking<Unit> {
        // Nothing about where these lists are says that they are somebody's own.
        val lists = mapOf(
            "Path" to (1..3).map { "http://panel.example.invalid:8080/ann/hunter2/$it.ts" },
            "Live path" to listOf("http://panel.example.invalid/live/ann/hunter2/7.m3u8"),
            "Query" to listOf("https://cdn.example.invalid/a/index.m3u8", "http://panel.example.invalid/play?mac=00:1A:79:00:00:01&stream=5"),
            "Key" to (1..3).map { "http://panel.example.invalid/play/a8F3kq0Zx91m/$it" },
        )
        // Public streams have keys, too. There each has its own. And in a large list, a few always have somebody's login.
        val open = (1..30).map { "https://cdn.example.invalid/out/v1/6477e6a1b5a3${it + 10}4e6a/index.m3u8" } +
            listOf("http://panel.example.invalid:8080/ann/hunter2/7", "http://ann:hunter2@cam.example.invalid/quay.m3u8")
        val a = newDb()
        for ((name, addresses) in lists + ("Open" to open)) {
            val id = a.sources().insert(Source(name = name, kind = SourceKind.M3U, url = "http://nas.example.invalid/${name.lowercase().replace(' ', '-')}.m3u"))
            a.channels().upsertAll(addresses.mapIndexed { i, address -> channel(id, "$name-$i").copy(streamUrl = address) })
        }
        val file = manager(a).export(includeCredentials = false, nowMillis = now)
        assertThat(file.sources.filter { it.streams.isNotEmpty() }.map { it.name }).containsExactly("Open")
        assertThat(file.sources.single { it.name == "Open" }.streams).hasSize(30)
        // The list is fetched again from where it is, as ever.
        assertThat(file.sources.none { it.credentialsOmitted }).isTrue()
        assertThat(file.sources.map { it.url }).contains("http://nas.example.invalid/live-path.m3u")
        assertThat(BackupCodec.encode(file)).doesNotContain("hunter2")
        assertThat(manager(a).export(includeCredentials = true, nowMillis = now).sources.none { it.streams.isEmpty() }).isTrue()
    }

    @Test
    fun `a playlist that downloads fine ignores the backup's copy`() = runBlocking<Unit> {
        val a = newDb()
        val free = a.sources().insert(
            Source(name = "Free list", kind = SourceKind.M3U, url = "https://lists.example.invalid/free/uk.m3u"),
        )
        loadChannels(a, free, "f1")
        val file = manager(a).export(includeCredentials = false, nowMillis = now)
        forgetDevice()
        val b = newDeviceB()
        var copies = 0
        val report = manager(b, copy = { _, _ -> copies++ }, sync = { s -> loadChannels(b, s.id, "f1") }).restore(file, now)
        assertThat(copies).isEqualTo(0)
        assertThat(report.providersFromCopy).isEmpty()
    }

    @Test
    fun `two accounts at one provider stay apart when the same backup comes a second time`() = runBlocking<Unit> {
        val a = newDb()
        for ((user, stream) in listOf("ann" to "s1", "ben" to "s2")) {
            val id = a.sources().insert(
                Source(name = "My IPTV", kind = SourceKind.XTREAM, url = "http://panel.example.invalid", username = user, password = "x"),
            )
            loadChannels(a, id, "s1", "s2")
            a.channels().setFavourite(a.channels().bySourceStream(id, stream)!!.id, true)
        }
        // Without the logins nothing tells one from the other.
        val file = manager(a).export(includeCredentials = false, nowMillis = now)

        val b = newDeviceB()
        manager(b).restore(file, now)
        val accounts = b.sources().observeAll().first().filter { it.name == "My IPTV" }.map { it.id }
        assertThat(accounts).hasSize(2)
        // Their logins are typed in, and their channels come.
        accounts.forEach { loadChannels(b, it, "s1", "s2") }
        manager(b).applyPending(now)
        suspend fun favourites() = b.channels().allForMatching().filter { it.favourite }.map { it.sourceId to it.streamId }
        assertThat(favourites()).containsExactly(accounts[0] to "s1", accounts[1] to "s2")

        assertThat(manager(b).restore(file, now).providersReused).isEqualTo(2)
        assertThat(favourites()).containsExactly(accounts[0] to "s1", accounts[1] to "s2")
    }

    @Test
    fun `all the servers of a provider come along, and any of them says which one it is`() {
        val provider = Source(
            name = "Harbour", kind = SourceKind.XTREAM, url = "http://one.example.invalid",
            otherUrls = "http://u:p@two.example.invalid:8080\nhttp://three.example.invalid", username = "ann", password = "x",
        )
        val with = BackupCodec.exportSource(provider, includeCredentials = true)
        assertThat(BackupCodec.restoreSource(with)).isEqualTo(provider)
        val without = BackupCodec.exportSource(provider, includeCredentials = false)
        assertThat(without.otherUrls).isEqualTo("http://two.example.invalid:8080\nhttp://three.example.invalid")
        // A backup from before there could be several.
        assertThat(BackupCodec.restoreSource(with.copy(otherUrls = null)).servers).containsExactly("http://one.example.invalid")

        val single = provider.copy(url = "http://three.example.invalid", otherUrls = null)
        assertThat(BackupCodec.sameProvider(single, with)).isTrue()
        assertThat(BackupCodec.sameProvider(single, without)).isTrue()
        assertThat(BackupCodec.sameProvider(single.copy(username = "bob"), with)).isFalse()
        assertThat(BackupCodec.sameProvider(single.copy(url = "http://four.example.invalid"), with)).isFalse()
    }

    @Test
    fun `provider playlist addresses are still cut to the server`() {
        listOf(
            "http://host.invalid:8080/get.php?username=u&password=p&type=m3u_plus",
            "http://host.invalid/playlist/alice/secret/m3u_plus",
            "http://host.invalid/a8F3kq0Zx91mB7/tv.m3u",
            "http://host.invalid/tv.m3u?t=9f8e7d6c5b4a3210",
            "http://u:p@host.invalid/tv.m3u",
        ).forEach { url ->
            assertThat(BackupCodec.isPublicAddress(url)).isFalse()
            val out = BackupCodec.exportSource(Source(name = "P", kind = SourceKind.M3U, url = url), includeCredentials = false)
            assertThat(out.url).isEqualTo(BackupCodec.serverOnly(url))
            assertThat(out.credentialsOmitted).isTrue()
        }
        assertThat(BackupCodec.isPublicAddress("https://iptv-org.github.io/iptv/countries/uk.m3u")).isTrue()
    }

    @Test
    fun `guide addresses carrying a login are spotted`() {
        assertThat(BackupCodec.looksLikeItHasLogin("http://h.invalid/xmltv.php?username=u&password=p")).isTrue()
        assertThat(BackupCodec.looksLikeItHasLogin("http://u:p@h.invalid/epg.xml")).isTrue()
        assertThat(BackupCodec.looksLikeItHasLogin("https://h.invalid/epg.xml.gz")).isFalse()
        assertThat(BackupCodec.looksLikeItHasLogin("https://h.invalid/epg.xml?country=uk")).isFalse()
    }

    @Test
    fun `device-only settings stay on the device`() {
        val tuner = mapOf("antenna_region_3" to "North", "delayed_tuner_guides" to setOf("box/1"), "idle_antenna_guide" to true)
        val raw = tuner + mapOf<String, Any?>("last_channel_id" to 42L, "app_mode" to "TV", ZAP to 0, "vod_synced_at:3" to 1L, "server_in_use:3" to "http://two.example")
        assertThat(BackupCodec.exportPreferences(raw, includeSecrets = true).keys).containsExactly(ZAP)
    }

    @Test
    fun `every preference type survives the file`() {
        val raw = mapOf<String, Any?>("b" to true, "i" to 3, "l" to 4L, "f" to 1.5f, "s" to "x", "set" to setOf("a", "b"))
        val restored = BackupCodec.restorePreferences(BackupCodec.exportPreferences(raw, includeSecrets = false), emptyMap())
        assertThat(restored).isEqualTo(raw)
    }

    @Test
    fun `files that are not backups are refused`() {
        assertThrows(BackupException::class.java) { BackupCodec.decode("{\"hello\":1}") }
        assertThrows(BackupException::class.java) { BackupCodec.decode("not json") }
        val future = BackupCodec.encode(BackupFile(version = BackupFile.VERSION + 1))
        val e = assertThrows(BackupException::class.java) { BackupCodec.decode(future) }
        assertThat(e.reason).isEqualTo(BackupException.Reason.TOO_NEW)
    }

    private companion object {
        const val ZAP = "zap_delay_millis"
        const val TMDB = "tmdb_api_key"
        const val OFF_CATS = "off_categories"
        const val TIMESHIFT = "timeshift_minutes"
        const val FRAME_RATE = "auto_frame_rate"
    }
}

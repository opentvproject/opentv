/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.ViewerRules
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Guide corrections through the repository, against a real (in-memory) database: a time offset is
 * applied to every kind of read, and a hand-picked guide beats the provider's id and the name
 * match and is what guide search and the offset dialog resolve to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class EpgCorrectionRepositoryTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var repo: EpgRepository
    private lateinit var settings: AppSettings

    private val hour = 60L * 60L * 1000L
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
        settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        val http = OkHttpClient()
        repo = EpgRepository(
            programmeDao = db.programmes(),
            feedDao = db.epgFeeds(),
            aliasDao = db.epgAliases(),
            channelDao = db.channels(),
            sourceDao = db.sources(),
            api = XtreamApi(http),
            http = http,
            settings = settings,
        )
    }

    @After
    fun tearDown() {
        // The settings object is process-wide: leave no correction behind for other tests.
        settings.epgOffsets.value.keys.toList().forEach { settings.setEpgOffset(it, 0) }
        db.close()
    }

    private fun programme(id: String, start: Long, title: String, description: String? = null) =
        Programme(
            feedId = 1, epgChannelId = id, startUtcMillis = start, endUtcMillis = start + hour,
            title = title, description = description,
        )

    private suspend fun channel(name: String, epgChannelId: String? = null, matched: String? = null): Channel {
        val sourceId = db.sources().enabled().firstOrNull()?.id
            ?: db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://example.invalid/list.m3u"))
        val c = Channel(
            sourceId = sourceId, streamId = name, name = name, displayName = name, groupKey = name.lowercase(),
            categoryId = null, logoUrl = null, epgChannelId = epgChannelId, matchedEpgId = matched,
            number = null, streamUrl = "http://example.invalid/$name",
        )
        db.channels().upsertAll(listOf(c))
        return db.channels().bySourceStream(sourceId, name)!!
    }

    @Test
    fun `an offset moves the guide window, now-next and finished reads`() = runBlocking<Unit> {
        db.programmes().upsertAll(
            listOf(
                programme("late", now - 2 * hour, "Published two hours ago"),
                programme("late", now - 4 * hour, "Long gone"),
            ),
        )
        assertThat(repo.observeWindow(now, now + hour).first()).isEmpty()

        settings.setEpgOffset("late", 120)

        assertThat(repo.observeWindow(now, now + hour).first().map { it.title })
            .containsExactly("Published two hours ago")
        assertThat(repo.observeWindowFor(listOf("late"), now, now + hour).first().single().startUtcMillis)
            .isEqualTo(now)
        assertThat(repo.observeNow(now + 1).first().map { it.title }).containsExactly("Published two hours ago")
        val (onNow, _) = repo.nowNext(listOf("late"), now + 1)
        assertThat(onNow?.title).isEqualTo("Published two hours ago")
        // Finished by the corrected clock: ended at now - 2h + 2h = ... only "Long gone" (ends now - 1h).
        assertThat(repo.finished(listOf("late"), now).map { it.title }).containsExactly("Long gone")
    }

    @Test
    fun `clearing an offset restores the published times`() = runBlocking<Unit> {
        db.programmes().upsertAll(listOf(programme("x", now, "Show")))
        settings.setEpgOffset("x", -60)
        assertThat(repo.observeWindow(now - hour, now + hour).first().single().startUtcMillis).isEqualTo(now - hour)
        settings.setEpgOffset("x", 0)
        assertThat(settings.epgOffsets.value).doesNotContainKey("x")
        assertThat(repo.observeWindow(now - hour, now + hour).first().single().startUtcMillis).isEqualTo(now)
    }

    @Test
    fun `offsets are clamped to fourteen hours either way`() {
        settings.setEpgOffset("far", 100 * 60)
        assertThat(settings.epgOffsets.value["far"]).isEqualTo(AppSettings.MAX_EPG_OFFSET_MINUTES)
    }

    @Test
    fun `a hand-picked guide beats the provider id and the name match`() = runBlocking<Unit> {
        val c = channel("Sky Arts", epgChannelId = "provider.id", matched = "name.match")
        repo.setManualOverride(c.id, "chosen.id")
        val stored = db.channels().bySourceStream(c.sourceId, c.streamId)!!
        assertThat(stored.epgCandidates).containsExactly("chosen.id", "provider.id", "name.match").inOrder()

        repo.setManualOverride(c.id, null)
        assertThat(db.channels().bySourceStream(c.sourceId, c.streamId)!!.epgCandidates)
            .containsExactly("provider.id", "name.match").inOrder()
    }

    @Test
    fun `the active guide is the first candidate that has programmes`() = runBlocking<Unit> {
        db.programmes().upsertAll(listOf(programme("name.match", now, "Something")))
        assertThat(repo.activeGuideId(listOf("chosen.empty", "name.match"), now)).isEqualTo("name.match")
        assertThat(repo.activeGuideId(listOf("nothing.a", "nothing.b"), now)).isEqualTo("nothing.a")
        assertThat(repo.activeGuideId(emptyList(), now)).isNull()
    }

    @Test
    fun `picking a guide searches guide channels by name or id, once per id`() = runBlocking<Unit> {
        db.epgAliases().upsertAll(
            listOf(
                EpgChannelAlias(1, "skyarts.uk", "Sky Arts", "skyarts"),
                EpgChannelAlias(2, "skyarts.uk", "Sky Arts", "skyarts"),
                EpgChannelAlias(1, "bbc4.uk", "BBC Four", "bbcfour"),
            ),
        )
        assertThat(repo.searchGuideChannels("arts").map { it.epgId }).containsExactly("skyarts.uk")
        assertThat(repo.searchGuideChannels("bbc4").map { it.displayName }).containsExactly("BBC Four")
        assertThat(repo.searchGuideChannels("a")).isEmpty()
    }

    @Test
    fun `guide search finds titles and descriptions and names the channel`() = runBlocking<Unit> {
        channel("Film4", matched = "film4")
        channel("Dave", epgChannelId = "dave")
        db.programmes().upsertAll(
            listOf(
                programme("film4", now + hour, "Columbo", "A detective story."),
                programme("dave", now + 2 * hour, "Taskmaster", "Featuring a Columbo impression."),
                programme("film4", now - 3 * hour, "Columbo: earlier"),
                programme("orphan", now + hour, "Columbo on a channel nobody has"),
            ),
        )
        val hits = repo.searchProgrammes("columbo", now, ViewerRules().over(emptyList()))
        assertThat(hits.map { it.programme.title }).containsExactly("Columbo", "Taskmaster").inOrder()
        assertThat(hits.first().channel.name).isEqualTo("Film4")
    }

    @Test
    fun `guide search treats percent and underscore literally`() = runBlocking<Unit> {
        channel("Hits", matched = "hits")
        db.programmes().upsertAll(
            listOf(
                programme("hits", now + hour, "100% Hits"),
                programme("hits", now + 2 * hour, "1000 Greatest"),
            ),
        )
        assertThat(repo.searchProgrammes("100%", now, ViewerRules().over(emptyList())).map { it.programme.title }).containsExactly("100% Hits")
    }
}

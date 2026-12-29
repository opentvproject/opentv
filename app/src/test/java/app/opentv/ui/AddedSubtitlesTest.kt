/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.test.core.app.ApplicationProvider
import app.opentv.player.ExternalSubtitle
import app.opentv.subtitles.SubtitleTestBed
import app.opentv.testing.ComposeScreen
import app.opentv.ui.vod.AddedSubtitles
import app.opentv.ui.vod.SubtitleSearch
import app.opentv.ui.vod.SubtitleSearchSheet
import app.opentv.ui.vod.framesPerSecond
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Subtitle files in the film player: which one is on, now and the next time, and looking for others. */
@RunWith(RobolectricTestRunner::class)
// Tall, so that all there is to say is on screen at once.
@Config(application = Application::class, sdk = [33], qualifiers = "w891dp-h1600dp")
class AddedSubtitlesTest {
    @get:Rule(order = 0) val screen = ComposeScreen()
    @get:Rule(order = 1) val bed = SubtitleTestBed()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** What the player was told, in order. */
    private val told = mutableListOf<String>()

    @After fun close() = scope.cancel()

    /** The film player on one title. Every call is somebody opening the title again. */
    private fun open(mediaKey: String = "movie:1"): AddedSubtitles {
        val added = AddedSubtitles(
            ApplicationProvider.getApplicationContext(), bed.subtitles, scope, mediaKey,
            showFile = { told += "file ${File(it.uri.path!!).readText().lines()[2]}" },
            showTrack = { group, index -> told += "track ${group.getTrackFormat(index).id}" },
        )
        run { added.restore() }
        return added
    }

    private fun run(work: suspend () -> Unit) {
        scope.launch { work() }
        idle()
    }

    /** Waits until nothing the film player has set going is still going. */
    private fun idle() = screen.until("everything to be done") { scope.coroutineContext.job.children.none() }

    private fun track(id: String, type: String, language: String?, flags: Int = 0, frameRate: Float = -1f): Tracks.Group {
        val format = Format.Builder().setId(id).setSampleMimeType(type).setLanguage(language)
            .setSelectionFlags(flags).setFrameRate(frameRate).build()
        return Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(type.startsWith("video")))
    }

    private fun srt(language: String?, flags: Int = 0) = track("own-$language", "application/x-subrip", language, flags)
    private val picture = track("picture", "video/avc", null, frameRate = 25f)
    private fun toast() = ShadowToast.getTextOfLatestToast().also { ShadowToast.reset() }

    private fun fetch(added: AddedSubtitles, id: Int) {
        bed.found = { listOf(bed.entry(id)) }
        run { added.fetch(bed.subtitles.search("movie:1", "en").single()) }
        assertThat(added.kept.single { it.shown }.fileId).isEqualTo(id)
    }

    // ---- Which one is on ----------------------------------------------------------------------

    @Test fun `what was on is on again the next time`() {
        fetch(open(), 7)
        assertThat(told).containsExactly("file Number 7")
        assertThat(toast()).contains("4")

        val again = open()
        assertThat(again.loaded?.shown).isTrue()
        assertThat(again.loaded?.language).isEqualTo("en")
        assertThat(again.others).isEmpty()
        assertThat(open("movie:2").loaded).isNull()
    }

    @Test fun `switched off, it stays off but isn't lost`() {
        val added = open()
        fetch(added, 7)
        added.passOver()
        screen.until("it to be off") { added.kept.none { it.shown } }
        // The player still has it, for when the film has to be started again.
        assertThat(added.loaded?.shown).isFalse()

        val again = open()
        assertThat(again.loaded).isNull()
        assertThat(again.others.map { it.fileId }).containsExactly(7L)
        again.show(again.others.single())
        screen.until("it to be on") { again.kept.single().shown }
        assertThat(open().loaded).isNotNull()
    }

    @Test fun `one of several`() {
        val added = open()
        fetch(added, 7)
        fetch(added, 8)
        assertThat(added.others.map { it.fileId }).containsExactly(7L)

        added.passOver()
        added.backOn()
        screen.until("the last one to be on") { added.kept.filter { it.shown }.map { it.fileId } == listOf(8L) }
        added.show(added.others.single())
        screen.until("the first one to be on") { added.kept.filter { it.shown }.map { it.fileId } == listOf(7L) }
        assertThat(bed.downloads).isEqualTo(2)
    }

    @Test fun `whatever was picked last is on, however quickly it went`() {
        val added = open()
        fetch(added, 7)
        fetch(added, 8)
        repeat(40) {
            val other = added.others.single()
            added.passOver()
            added.backOn()
            added.show(other)
            idle()
            assertThat(added.kept.filter { it.shown }).containsExactly(other.copy(shown = true))
        }
    }

    @Test fun `a file from this device is kept too`() {
        val file = File(bed.folder.parentFile, "mine.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nMine\n") }
        val added = open("rec:4")
        added.add(Uri.fromFile(file), "My film.srt", "application/x-subrip")
        screen.until("it to be on") { added.kept.any { it.shown } }
        file.delete()

        assertThat(told).containsExactly("file Mine")
        assertThat(open("rec:4").loaded?.label).isEqualTo("My film")
        assertThat(added.canSearch).isFalse()
    }

    // ---- By themselves ------------------------------------------------------------------------

    @Test fun `a title's own subtitles come first`() {
        bed.found = { listOf(bed.entry(7)) }
        open().switchOn(Tracks(listOf(picture, srt("ger"), srt("eng"))))
        idle()
        assertThat(told).containsExactly("track own-eng")
        assertThat(bed.server.requests).isEmpty()
    }

    @Test fun `without any in the language, the best one is found`() {
        bed.found = { listOf(bed.entry(7)) }
        open().switchOn(Tracks(listOf(picture, srt("ger"), srt("eng", C.SELECTION_FLAG_FORCED))))
        idle()
        assertThat(told).containsExactly("file Number 7")
        assertThat(toast()).contains("OpenSubtitles")
        // The next time it is there without asking anybody.
        bed.server.requests.clear()
        val again = open()
        assertThat(again.loaded).isNotNull()
        again.switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(bed.server.requests).isEmpty()
    }

    @Test fun `however often the player starts the title, it is looked for once`() {
        bed.leftToday = 0
        bed.found = { listOf(bed.entry(7)) }
        val added = open()
        repeat(3) { added.switchOn(Tracks(listOf(picture))); idle() }
        assertThat(bed.downloads).isEqualTo(1)

        // Unless nobody could be asked, which is when it has to start again.
        bed.unreachable = true
        val other = open("movie:2")
        other.switchOn(Tracks(listOf(picture)))
        idle()
        bed.unreachable = false
        bed.leftToday = 5
        other.switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(told).containsExactly("file Number 7")
    }

    @Test fun `somebody who has chosen is left alone`() {
        bed.found = { listOf(bed.entry(7)) }
        val added = open()
        added.passOver()
        added.switchOn(Tracks(listOf(picture, srt("eng"))))
        idle()
        assertThat(told).isEmpty()

        // And so is somebody who switched it off here the last time.
        fetch(added, 7)
        added.passOver()
        screen.until("it to be off") { added.kept.none { it.shown } }
        told.clear()
        open().switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(told).isEmpty()
    }

    @Test fun `why there are none is said`() {
        open().switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(toast()).contains("English")

        bed.found = { listOf(bed.entry(7)) }
        bed.leftToday = 0
        open().switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(toast()).contains("used up")

        // Not that there is no internet, though: nobody asked.
        bed.unreachable = true
        open().switchOn(Tracks(listOf(picture)))
        idle()
        assertThat(toast()).isNull()
        assertThat(told).isEmpty()
    }

    @Test fun `the speed of the picture`() {
        assertThat(Tracks(listOf(srt("eng"), picture)).framesPerSecond()).isEqualTo(25f)
        assertThat(Tracks(listOf(track("picture", "video/avc", null))).framesPerSecond()).isNull()
        assertThat(Tracks.EMPTY.framesPerSecond()).isNull()
    }

    // ---- Looking for them ---------------------------------------------------------------------

    private fun search(mediaKey: String = "movie:1"): SubtitleSearch {
        val search = SubtitleSearch(bed.subtitles, open(mediaKey), scope, mediaKey, { 25f }, onDone = { told += "done" })
        search.open()
        screen.show { SubtitleSearchSheet(search, bed.account) }
        return search
    }

    private fun shows(text: String) = screen.texts().any { text in it }

    @Test fun `looking for subtitles and picking one`() {
        bed.found = { listOf(bed.entry(7, "Nosferatu", 1922), bed.entry(8, "Nosferatu the Vampyre", 1979)) }
        search()
        screen.until("what was found") { shows("r7") && shows("Nosferatu (1922)") }
        assertThat(screen.texts()).contains("Subtitles provided by OpenSubtitles.com")
        // One that belongs to something called otherwise says so.
        assertThat(shows("Nosferatu the Vampyre (1979)")).isTrue()

        screen.press("r7")
        screen.until("it to be on") { "done" in told }
        assertThat(told).containsExactly("file Number 7", "done").inOrder()
        screen.until("it to be marked") { shows("On this device") }

        // Again costs nothing.
        screen.press("r7")
        assertThat(told.takeLast(2)).containsExactly("file Number 7", "done").inOrder()
        assertThat(bed.downloads).isEqualTo(1)
    }

    @Test fun `with none left today it offers to sign in, below the one that was pressed`() {
        bed.found = { listOf(bed.entry(7), bed.entry(8)) }
        bed.leftToday = 0
        search()
        screen.until("what was found") { shows("r8") }
        screen.press("r7")
        screen.until("the reason") { shows("used up") }
        val texts = screen.texts()
        assertThat(texts.indexOfFirst { "used up" in it }).isGreaterThan(texts.indexOf("r7"))
        assertThat(texts.indexOfFirst { "used up" in it }).isLessThan(texts.indexOf("r8"))
        assertThat(texts).contains("Sign in to OpenSubtitles")

        bed.leftToday = 20
        run { bed.account.signIn("ada", "x") }
        screen.until("the reason to go") { !shows("used up") && !shows("Sign in to") }
        screen.press("r7")
        screen.until("it to be on") { "done" in told }
    }

    @Test fun `nothing found, in another language, and under another name`() {
        search("movie:2")
        screen.until("that there is nothing") { shows("None found in English") }

        screen.press("Language")
        screen.until("the languages") { shows("Afrikaans") }
        bed.found = { listOf(bed.entry(7)) }
        screen.press("Afrikaans")
        screen.until("what was found") { shows("r7") }
        assertThat(bed.server.requests.last().query["languages"]).isEqualTo("af")
        assertThat(bed.settings.subtitleLanguage.value).isEqualTo("af")
    }

    @Test fun `trouble can be tried again`() {
        bed.unreachable = true
        bed.found = { listOf(bed.entry(7)) }
        search()
        screen.until("the trouble") { shows("could not be reached") }
        bed.unreachable = false
        screen.press("Try again")
        screen.until("what was found") { shows("r7") }
    }
}

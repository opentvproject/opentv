/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.repo.CatalogRepository.SyncResult
import app.opentv.data.repo.PlaylistFiles
import app.opentv.data.repo.SourceRepository
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.onboarding.AddSourceScreen
import app.opentv.ui.settings.hostOf
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A playlist on the device is chosen, instead of typing where it is with a remote (#254). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class PlaylistFileTest {

    @get:Rule val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val modeAsBefore = AppSettings.get(app).appMode.value
    private val folder get() = app.getExternalFilesDir(null)!!
    private val chosen = Uri.parse("content://documents.invalid/document/msf%3A12")

    @Before
    fun setUp() {
        forgetOtherTests()
        folder.deleteRecursively()
        graph.settings.setAppMode(AppSettings.AppMode.PHONE)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        graph.settings.setAppMode(modeAsBefore)
        folder.deleteRecursively()
        ServiceLocator.resetForTests()
    }

    private fun put(name: String, minute: Int, vararg channels: String) = File(folder, name).apply {
        parentFile!!.mkdirs()
        writeText(playlist(*channels))
        setLastModified(minute * 60_000L)
    }

    private fun playlist(vararg channels: String) =
        "#EXTM3U\n" + channels.joinToString("") { "#EXTINF:-1,$it\nhttp://quay.invalid/$it.ts\n" }

    private fun open() {
        val sources = SourcesViewModel(app)
        screen.show { AddSourceScreen(sources, onFinished = {}) }
        screen.press("M3U playlist URL")
    }

    private fun addPicker() = shadowOf(app.packageManager).run {
        val picker = ComponentName("com.android.documentsui", "com.android.documentsui.picker.PickActivity")
        addActivityIfNotPresent(picker)
        addIntentFilterForActivity(
            picker,
            IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataType("*/*")
            },
        )
    }

    /** A device whose file manager takes back what was chosen as soon as OpenTV closes, as some do. */
    private inner class Lender : ContextWrapper(app) {
        private val resolver = object : ContentResolver(app) {
            override fun takePersistableUriPermission(uri: Uri, modeFlags: Int): Unit = throw SecurityException("Only lent")
        }

        override fun getContentResolver(): ContentResolver = resolver

        /** Chooses the file [where] with [content] in it. Where OpenTV keeps it. */
        fun choose(where: String, content: () -> InputStream): File {
            val lent = Uri.parse("content://files.invalid/$where")
            shadowOf(resolver as ContentResolver).registerInputStreamSupplier(lent) { content() }
            return SourceRepository.localFile(runBlocking { PlaylistFiles(this@Lender).addressOf(lent) }!!)!!
        }
    }

    private fun load(address: String): SyncResult = runBlocking {
        val id = graph.sourceRepository.save(Source(name = "Mine", kind = SourceKind.M3U, url = address))
        graph.catalogRepository.sync(graph.sourceRepository.byId(id)!!, System.currentTimeMillis())
    }

    @Test
    fun `those in the app's own folder are found, the newest first`() {
        put("old.m3u", 1, "One")
        put("Lists/new.M3U8", 2, "Two")
        put("Backups/opentv-backup.json", 3)
        put("a/b/c/d/deep.m3u", 4)
        assertThat(runBlocking { PlaylistFiles(app).list() }.map { it.name }).containsExactly("new.M3U8", "old.m3u").inOrder()
    }

    @Test
    fun `one of them is chosen from a list, and loads`() {
        val mine = put("my list.m3u", 1, "Harbour", "Quay")
        open()
        screen.press(CHOOSE)
        screen.until("the list") { "my list.m3u" in screen.texts() }
        screen.press("my list.m3u")
        val address = Uri.fromFile(mine).toString()
        assertThat(screen.written()).contains(address)
        assertThat(screen.enabled("Save and load")).isTrue()
        assertThat((load(address) as SyncResult.Success).channelCount).isEqualTo(2)
    }

    @Test
    fun `with nothing there and no file picker, it says where to put one`() {
        open()
        screen.press(CHOOSE)
        screen.until("the list") { "No playlists found." in screen.texts() }
        assertThat(screen.texts().any { folder.path in it }).isTrue()
        assertThat(screen.texts()).doesNotContain("Look elsewhere")
        screen.press("Cancel")
        assertThat(screen.texts()).doesNotContain("No playlists found.")
    }

    @Test
    fun `with nothing there the file picker opens, and what is chosen goes by its name`() {
        addPicker()
        open()
        screen.press(CHOOSE)
        screen.until("the file picker") { shadowOf(screen.activity).peekNextStartedActivityForResult() != null }
        val asked = shadowOf(screen.activity).nextStartedActivityForResult
        assertThat(asked.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        shadowOf(screen.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(chosen))
        screen.until("the address") { screen.written().any { it.startsWith("$chosen#") } }
        assertThat(app.contentResolver.persistedUriPermissions.map { it.uri }).containsExactly(chosen)
    }

    @Test
    fun `with a list the rest of the device is one press further`() {
        addPicker()
        put("mine.m3u", 1, "Harbour")
        open()
        screen.press(CHOOSE)
        screen.until("the list") { "mine.m3u" in screen.texts() }
        assertThat(shadowOf(screen.activity).nextStartedActivityForResult).isNull()
        screen.press("Look elsewhere")
        assertThat(shadowOf(screen.activity).nextStartedActivityForResult.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        assertThat(screen.texts()).doesNotContain("mine.m3u")
    }

    /**
     * The form for a new provider, or for the one with this [id]. On a box with little memory, Android closes OpenTV as
     * soon as the file picker is in front of it, and what was chosen comes to an app that has just started.
     */
    private inner class Form(id: Long? = null) {
        private var sources by mutableStateOf<SourcesViewModel?>(SourcesViewModel(app))

        init {
            addPicker()
            screen.show {
                val pages = rememberSaveableStateHolder()
                sources?.let { pages.SaveableStateProvider("form") { AddSourceScreen(it, onFinished = {}, editingSourceId = id) } }
            }
        }

        fun chooseAcrossRestart() {
            screen.press(CHOOSE)
            screen.until("the file picker") { shadowOf(screen.activity).peekNextStartedActivityForResult() != null }
            val asked = shadowOf(screen.activity).nextStartedActivityForResult
            sources = null
            screen.settle()
            assertThat(screen.texts()).isEmpty()
            shadowOf(screen.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(chosen))
            sources = SourcesViewModel(app)
            screen.until("what was chosen") { screen.written().any { it.startsWith("$chosen#") } }
            // With a remote, one goes on from where one was.
            assertThat(screen.highlighted()).containsExactly(CHOOSE)
        }
    }

    @Test
    fun `the form is as it was when OpenTV had to start again behind the file picker`() {
        graph.settings.setAppMode(AppSettings.AppMode.TV)
        val form = Form()
        screen.press("Type it on the TV instead")
        screen.press("M3U playlist URL")
        screen.fill("Name (optional)", "Quay")
        form.chooseAcrossRestart()
        assertThat(screen.written()).contains("Quay")
    }

    /** One from a backup without logins waits for its file to be chosen again. */
    @Test
    fun `likewise for a provider that is there already`() {
        val form = Form(runBlocking { graph.sourceRepository.save(Source(name = "Quay", kind = SourceKind.M3U, url = "file://")) })
        screen.until("the provider") { "Quay" in screen.written() }
        screen.fill("Name (optional)", "Pier")
        form.chooseAcrossRestart()
        // Not even when the list of providers comes in again.
        screen.settle()
        assertThat(screen.written()).contains("Pier")
        assertThat(screen.written().filter { it.startsWith("$chosen#") }).hasSize(1)
    }

    @Test
    fun `a file that is only lent is copied, and no other is touched for it`() {
        val first = Lender().choose("a/playlist.m3u") { playlist("Harbour").byteInputStream() }
        assertThat(first.path).isEqualTo(File(folder, "playlist.m3u").path)
        // Another provider's, of the same name.
        val second = Lender().choose("b/playlist.m3u") { playlist("Quay", "Pier").byteInputStream() }
        assertThat(second.name).isEqualTo("playlist (2).m3u")
        assertThat(first.readText()).isEqualTo(playlist("Harbour"))
        assertThat(second.readText()).isEqualTo(playlist("Quay", "Pier"))
        // The same once more needs no other copy.
        assertThat(Lender().choose("b/playlist.m3u") { playlist("Quay", "Pier").byteInputStream() }).isEqualTo(second)
        assertThat(folder.list()!!.toList()).containsExactly("playlist.m3u", "playlist (2).m3u")
    }

    @Test
    fun `one in the app's own folder that a file manager lends stays as it is`() {
        val mine = put("mine.m3u", 1, "Harbour", "Quay")
        assertThat(Lender().choose("Android/data/mine.m3u") { mine.inputStream() }.path).isEqualTo(mine.path)
        assertThat(mine.readText()).isEqualTo(playlist("Harbour", "Quay"))
        assertThat(folder.list()!!.toList()).containsExactly("mine.m3u")
    }

    @Test
    fun `a refresh reads the chosen file as it is by then`() {
        val address = "$chosen#My%20list.m3u"
        val files = shadowOf(app.contentResolver)
        files.registerInputStreamSupplier(chosen) { playlist("Harbour").byteInputStream() }
        assertThat((load(address) as SyncResult.Success).channelCount).isEqualTo(1)
        files.registerInputStreamSupplier(chosen) { playlist("Harbour", "Quay", "Pier").byteInputStream() }
        val source = runBlocking { graph.sourceRepository.enabled() }.single()
        assertThat(source.url).isEqualTo(address)
        val again = runBlocking { graph.catalogRepository.sync(source, System.currentTimeMillis()) }
        assertThat((again as SyncResult.Success).channelCount).isEqualTo(3)
        assertThat(runBlocking { graph.sourceRepository.test(source) }.getOrThrow()).isEqualTo("Found My list.m3u.")
    }

    @Test
    fun `a chosen file that is gone says so, and the channels stay`() {
        val address = "$chosen#My%20list.m3u"
        val files = shadowOf(app.contentResolver)
        files.registerInputStreamSupplier(chosen) { playlist("Harbour").byteInputStream() }
        load(address)
        files.registerInputStreamSupplier(chosen) { throw FileNotFoundException() }
        val source = runBlocking { graph.sourceRepository.enabled() }.single()
        val again = runBlocking { graph.catalogRepository.sync(source, System.currentTimeMillis()) }
        assertThat((again as SyncResult.Failed).reason).startsWith("My list.m3u can't be opened any more.")
        assertThat(runBlocking { graph.database.channels().countForSource(source.id) }).isEqualTo(1)
        assertThat(runBlocking { graph.sourceRepository.test(source) }.exceptionOrNull()?.message).startsWith("My list.m3u can't be opened")
    }

    /** On the list of providers, and under the box for the address. */
    @Test
    fun `a chosen file is called by its name`() {
        val address = "$chosen#A%2Bmine%20%231.m3u"
        assertThat(SourceRepository.isLocal(address)).isTrue()
        assertThat(SourceRepository.localFile(address)).isNull()
        assertThat(SourceRepository.normaliseUrl(" $address ", SourceKind.M3U)).isEqualTo(address)
        assertThat(hostOf(address)).isEqualTo("A+mine #1.m3u")
        assertThat(hostOf("content://documents.invalid/document/primary%3ALists%2Fa+b.m3u")).isEqualTo("a+b.m3u")
        assertThat(hostOf("content://documents.invalid/document/100%.m3u")).isEqualTo("100%.m3u")
        assertThat(hostOf("file:///storage/emulated/0/Android/data/app.opentv/files/My%20list%20100%25.m3u")).isEqualTo("My list 100%.m3u")
        assertThat(hostOf("file:///sdcard/My list #2.m3u")).isEqualTo("My list #2.m3u")
        assertThat(hostOf("http://quay.invalid/list.m3u")).isEqualTo("quay.invalid")
        assertThat(hostOf("http://quay.invalid/100%.m3u")).isEqualTo("quay.invalid")
    }

    private companion object {
        const val CHOOSE = "Choose a playlist file"
    }
}

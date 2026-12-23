/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.SourceRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Providers are told apart by their names on every page, so two without one mustn't be called the same. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ProviderNameTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java).build()
    private val sources = SourceRepository(db.sources(), XtreamApi(OkHttpClient()), StalkerApi(OkHttpClient()))

    @After
    fun tearDown() = db.close()

    private fun add(name: String, kind: SourceKind = SourceKind.XTREAM): Source = runBlocking {
        val id = sources.save(sources.prepared(Source(name = name, kind = kind, url = "http://panel.example")))
        sources.byId(id)!!
    }

    @Test
    fun `providers without a name are numbered`() {
        assertThat(add("").name).isEqualTo("My provider")
        assertThat(add(" ", SourceKind.STALKER).name).isEqualTo("My provider 2")
        assertThat(add("").name).isEqualTo("My provider 3")
        assertThat(add("", SourceKind.M3U).name).isEqualTo("My playlist")
    }

    @Test
    fun `a name that was typed stays as it is`() {
        add("Harbour")
        assertThat(add("Harbour").name).isEqualTo("Harbour")
        assertThat(add("my provider").name).isEqualTo("my provider")
        assertThat(add("").name).isEqualTo("My provider 2")
    }

    @Test
    fun `trying again after a first failure doesn't count its own name`() = runBlocking<Unit> {
        val first = add("")
        assertThat(sources.prepared(first.copy(name = "", password = "p2")).name).isEqualTo("My provider")
        assertThat(sources.prepared(first).name).isEqualTo("My provider")
    }
}

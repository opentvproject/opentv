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
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.antenna.Antenna
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.liveGroupKey
import app.opentv.data.repo.liveGroupLabel
import app.opentv.data.repo.migrateLiveHiddenCategories
import app.opentv.data.repo.offLiveGroupKeys
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hidden Live TV groups, as the sync bundle carries them and the migration applies them.
 *
 * The same provider name on two sources is one group to the user, so hiding it must switch off
 * both copies, and a bundle from another device must find its group by name, not by source id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LiveCategoryGroupsTest {

    private lateinit var settings: AppSettings

    private val sports1 = Category(id = "10", sourceId = 1L, name = "US| SPORTS", kind = StreamKind.LIVE)
    private val sports2 = Category(id = "77", sourceId = 2L, name = "US| SPORTS", kind = StreamKind.LIVE)
    private val news1 = Category(id = "11", sourceId = 1L, name = "US| NEWS", kind = StreamKind.LIVE)

    @Before
    fun setUp() {
        settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        settings.setCategoriesOff(settings.offCategories.value, false)
        settings.setUserHiddenLiveCategories(emptySet())
    }

    @Test
    fun `skip reading live categories until there is a group to hide`() = runBlocking<Unit> {
        val reads = mutableListOf<String>()
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ ->
                if (sql.contains("FROM categories", ignoreCase = true)) reads.add(sql)
            }, Runnable::run).build()
        try {
            TestCatalog(db, settings).use { catalog ->
                catalog.repository.applyPendingLiveHides()
                assertThat(reads).isEmpty()

                val key = liveGroupKey(sports1)
                settings.setUserHiddenLiveCategories(setOf(key))
                catalog.repository.applyPendingLiveHides()
                assertThat(reads).isNotEmpty()
                assertThat(settings.userHiddenLiveCategories.value).containsExactly(key)
            }
        } finally {
            settings.setUserHiddenLiveCategories(emptySet())
            db.close()
        }
    }

    @Test
    fun `a group is off in the bundle only when every provider copy of it is off`() {
        val sportsKey = liveGroupKey(sports1)

        val oneCopyOff = setOf(AppSettings.categoryKey(1L, "10"))
        assertThat(offLiveGroupKeys(oneCopyOff, listOf(sports1, sports2, news1))).doesNotContain(sportsKey)

        val bothOff = setOf(AppSettings.categoryKey(1L, "10"), AppSettings.categoryKey(2L, "77"))
        assertThat(offLiveGroupKeys(bothOff, listOf(sports1, sports2, news1))).containsExactly(sportsKey)
    }

    @Test
    fun `a TV tuner's category is the same whatever it is called, and no other TV's business`() {
        val tuner = Category(id = Antenna.CATEGORY, sourceId = ANTENNA_ID, name = "TV tuner HD", kind = StreamKind.LIVE)
        assertThat(liveGroupKey(tuner.copy(name = "TV-Tuner"))).isEqualTo(liveGroupKey(tuner))
        assertThat(liveGroupKey(tuner)).isNotEqualTo(liveGroupKey(tuner.copy(sourceId = 1L)))
        assertThat(liveGroupLabel(tuner)).isEqualTo("TV tuner HD")
        assertThat(offLiveGroupKeys(setOf(AppSettings.categoryKey(ANTENNA_ID, Antenna.CATEGORY)), listOf(tuner, news1))).isEmpty()
    }

    @Test
    fun `a hidden group switches off every provider copy of it`() {
        settings.setUserHiddenLiveCategories(setOf(liveGroupKey(sports1)))

        migrateLiveHiddenCategories(settings, listOf(sports1, sports2, news1))

        assertThat(settings.offCategories.value)
            .containsExactly(AppSettings.categoryKey(1L, "10"), AppSettings.categoryKey(2L, "77"))
        assertThat(settings.userHiddenLiveCategories.value).isEmpty()
    }

    @Test
    fun `a group hidden when other alphabets were left out is found by its former key`() {
        val headlines = Category(id = "20", sourceId = 1L, name = "RU| НОВОСТИ", kind = StreamKind.LIVE)
        val films = Category(id = "21", sourceId = 1L, name = "КИНО", kind = StreamKind.LIVE)
        settings.setUserHiddenLiveCategories(setOf("ru", "21"))
        migrateLiveHiddenCategories(settings, listOf(headlines, films, news1))
        assertThat(settings.offCategories.value)
            .containsExactly(AppSettings.categoryKey(1L, "20"), AppSettings.categoryKey(1L, "21"))
        assertThat(settings.userHiddenLiveCategories.value).isEmpty()

        // But where a category is really called RU, that is the one.
        settings.setCategoriesOff(settings.offCategories.value, false)
        settings.setUserHiddenLiveCategories(setOf("ru"))
        val russia = Category(id = "22", sourceId = 1L, name = "RU", kind = StreamKind.LIVE)
        migrateLiveHiddenCategories(settings, listOf(headlines, films, russia))
        assertThat(settings.offCategories.value).containsExactly(AppSettings.categoryKey(1L, "22"))
    }

    @Test
    fun `a hidden group waits while the catalogue has no categories`() {
        settings.setUserHiddenLiveCategories(setOf(liveGroupKey(sports1)))

        migrateLiveHiddenCategories(settings, emptyList())

        assertThat(settings.userHiddenLiveCategories.value).containsExactly(liveGroupKey(sports1))
        assertThat(settings.offCategories.value).isEmpty()
    }

    @Test
    fun `a hidden group no synced category matches yet is kept for a later sync`() {
        // A bundle hides Sports and News, but only News has been synced. Sports must survive the
        // migration, or the hide is lost for good.
        settings.setUserHiddenLiveCategories(setOf(liveGroupKey(sports1), liveGroupKey(news1)))

        migrateLiveHiddenCategories(settings, listOf(news1))

        assertThat(settings.offCategories.value).containsExactly(AppSettings.categoryKey(1L, "11"))
        assertThat(settings.userHiddenLiveCategories.value).containsExactly(liveGroupKey(sports1))

        migrateLiveHiddenCategories(settings, listOf(sports1, news1))

        assertThat(settings.offCategories.value)
            .containsExactly(AppSettings.categoryKey(1L, "11"), AppSettings.categoryKey(1L, "10"))
        assertThat(settings.userHiddenLiveCategories.value).isEmpty()
    }
}

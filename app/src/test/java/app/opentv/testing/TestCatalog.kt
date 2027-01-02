/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.db.ChannelDao
import app.opentv.data.db.MovieDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.ServerDevice
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.portal.PortalLibrary
import app.opentv.data.repo.portal.PortalNotes
import app.opentv.data.repo.server.MediaServers
import app.opentv.data.repo.server.ServerLibrary
import app.opentv.data.repo.server.ServerNotes
import java.io.Closeable
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import okhttp3.OkHttpClient

/** The catalogue and the media servers behind it, put together the way the app does, on a test's own database. */
class TestCatalog(
    private val db: OpenTvDatabase,
    settings: AppSettings,
    private val http: OkHttpClient = OkHttpClient(),
    private val device: ServerDevice = ServerDevice(name = "Lounge TV", id = "device-1", appVersion = "0.16.0"),
    private val plex: PlexApi = PlexApi(http, device),
    tuners: HdHomeRunApi = HdHomeRunApi(http, ask = { emptyFlow() }),
    private val clock: () -> Long = System::currentTimeMillis,
    onSourceDeleted: suspend (Long) -> Unit = {},
    channels: ChannelDao = db.channels(),
    movies: MovieDao = db.movies(),
    series: SeriesDao = db.series(),
    api: XtreamApi = XtreamApi(http),
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder = Files.createTempDirectory("servers").toFile()

    val notes = ServerNotes(folder)

    val servers = startServers(notes)

    /** By itself it is what the next run of the app has. The one before is still there too, as nothing here stops it. */
    fun startServers(notes: ServerNotes = ServerNotes(folder)): MediaServers = MediaServers(
        db = db,
        notes = notes,
        plex = plex,
        jellyfin = JellyfinApi(http, device),
        scope = scope,
        clock = clock,
    )

    val library = ServerLibrary(
        servers = servers,
        notes = notes,
        categories = db.categories(),
        movies = db.movies(),
        series = db.series(),
        episodes = db.episodes(),
        positions = db.positions(),
        profiles = db.profiles(),
        settings = settings,
    )

    val portalNotes = PortalNotes(folder.resolve("portals"))

    val portals = PortalLibrary(
        api = StalkerApi(http),
        notes = portalNotes,
        categories = db.categories(),
        movies = db.movies(),
        series = db.series(),
        episodes = db.episodes(),
        settings = settings,
        clock = clock,
        gapMillis = 0,
        againMillis = 0,
    )

    val repository = CatalogRepository(
        sourceDao = db.sources(),
        channelDao = channels,
        categoryDao = db.categories(),
        movieDao = movies,
        seriesDao = series,
        episodeDao = db.episodes(),
        positionDao = db.positions(),
        recordingDao = db.recordings(),
        api = api,
        stalkerApi = StalkerApi(http),
        mediaServers = servers,
        serverLibrary = library,
        portalLibrary = portals,
        tuners = tuners,
        http = http,
        settings = settings,
        onSourceDeleted = onSourceDeleted,
    )

    override fun close() {
        scope.cancel()
        folder.deleteRecursively()
    }
}

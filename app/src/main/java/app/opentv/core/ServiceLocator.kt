/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.media3.common.C
import app.opentv.BuildConfig
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupManager
import app.opentv.backup.Restores
import app.opentv.data.db.ImportProgrammeDao
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.parser.GuideAddresses
import app.opentv.data.remote.AddressLogin
import app.opentv.data.remote.HdHomeRunApi
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.StremioClient
import app.opentv.data.remote.XtreamApi
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.ServerAuth
import app.opentv.data.remote.server.ServerDevice
import app.opentv.data.remote.server.SignedInServers
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.DownloadRepository
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.PlaylistFiles
import app.opentv.data.repo.GuideUpdates
import app.opentv.data.repo.RecordingRepository
import app.opentv.data.repo.ReminderRepository
import app.opentv.data.repo.SourceRepository
import app.opentv.data.repo.portal.PortalLibrary
import app.opentv.data.repo.portal.PortalNotes
import app.opentv.data.repo.server.HomeDevices
import app.opentv.data.repo.server.MediaServers
import app.opentv.data.repo.server.ServerLibrary
import app.opentv.data.repo.server.ServerNotes
import app.opentv.data.repo.server.ServerWatchListener
import app.opentv.player.LivePlaybackSession
import app.opentv.player.MissingDecoders
import app.opentv.player.SoundKeeper
import app.opentv.player.SpeakerFocus
import app.opentv.recording.RecordingEngine
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Hand-rolled dependency container.
 *
 * Hilt would be the conventional choice. It is deliberately not used: it adds an annotation
 * processor, a build-time graph, and a class of error message that is genuinely hard to read,
 * in exchange for wiring roughly a dozen objects. For a project whose main hope is drive-by
 * contributions from people fixing their own bugs, "you can read the whole graph in one file"
 * is worth more than the ceremony.
 */
object ServiceLocator {

    @Volatile private var instance: Graph? = null

    fun get(context: Context): Graph =
        instance ?: synchronized(this) {
            instance ?: Graph(context.applicationContext).also { instance = it }
        }

    /**
     * Tests only. Robolectric gives every test a fresh sandbox, but this object outlives it, so
     * without a reset the next test reuses a database whose SQLite connection belonged to the
     * previous sandbox and fails with "Illegal connection pointer".
     */
    @androidx.annotation.VisibleForTesting
    fun resetForTests() = synchronized(this) {
        instance?.closeDatabase()
        instance = null
    }

    class Graph(context: Context) {
        private val appContext = context.applicationContext

        val settings: AppSettings by lazy { AppSettings.get(appContext) }

        private val databaseHolder = lazy { OpenTvDatabase.build(context) }
        val database: OpenTvDatabase by databaseHolder

        internal fun closeDatabase() {
            // Stop the long-lived work first: it queries the database, and a query that lands
            // after close() is the "Illegal connection pointer" this reset exists to prevent.
            scope.cancel()
            if (databaseHolder.isInitialized()) database.close()
        }

        /** For what has to be finished after the screen that asked for it has gone. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                // Race IPv6/IPv4 connections instead of waiting for a broken route to time out.
                .fastFallback(true)
                .connectTimeout(15, TimeUnit.SECONDS)
                // Generous: catalogue endpoints on a busy panel can take a long time to
                // produce 40,000 rows, and timing out mid-list is worse than waiting.
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.MINUTES)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                // Here and not on each client, because all the others are made from this one: films,
                // posters, downloads and casting all need a media server's login.
                .addNetworkInterceptor(ServerAuth(serverDevice) { signedInServers.now() })
                // The same goes for the login in a playlist's or a guide's address.
                .also(addressLogin::on)
                .build()
        }

        /** Signs in with the logins in the addresses the user typed in, for whatever is on those servers. */
        val addressLogin: AddressLogin by lazy {
            AddressLogin {
                database.sources().observeAll().first().flatMap { it.servers + GuideAddresses.split(it.epgUrl) } +
                    database.epgFeeds().all().mapNotNull { it.url }
            }
        }

        /** A backup, or a copy from another device, that is being put back. */
        val restores by lazy { Restores(scope) { BackupManager.from(appContext) } }

        /** How this app introduces itself to a media server, which lists its devices by these. */
        val serverDevice: ServerDevice by lazy {
            // What the user called this device, where Android knows, or else its model.
            val name = Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
            ServerDevice(name?.ifBlank { null } ?: Build.MODEL, id = settings.syncDeviceId, appVersion = BuildConfig.VERSION_NAME)
        }

        private val signedInServers by lazy { SignedInServers(database.sources().observeAll(), scope) }

        /**
         * A separate client for the player's data source. A live stream is an effectively
         * infinite HTTP response body, so the catalogue client's five-minute [callTimeout] would
         * guillotine every live channel at that mark — here there is no overall call timeout, only
         * a read timeout that catches a genuinely dead connection. Cross-protocol redirects are
         * followed explicitly because IPTV stream URLs routinely bounce http→https onto a CDN, and
         * a client that stops at the redirect surfaces as "lost connection to server".
         */
        val streamingHttpClient: OkHttpClient by lazy {
            httpClient.newBuilder()
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build()
        }

        /**
         * For logos and posters. It has its own queue (OkHttp runs five requests at a time to one
         * host), so a page of slow artwork never holds up a stream or the catalogue from the same
         * server.
         */
        val imageHttpClient: OkHttpClient by lazy {
            httpClient.newBuilder()
                .dispatcher(Dispatcher())
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(1, TimeUnit.MINUTES)
                .build()
        }

        /** Everything with a picture asks for the sound here, so that other apps' music stops for it. */
        val sound: SoundKeeper by lazy { SoundKeeper(SpeakerFocus(appContext, C.AUDIO_CONTENT_TYPE_MOVIE)) }

        private val lazyLivePlaybackSession = lazy {
            LivePlaybackSession(appContext, streamingHttpClient, settings, sound, onSessionFinished = { diagnostics.record(it) })
        }

        /** One live player shared by the guide preview and the full-screen live destination. */
        val livePlaybackSession: LivePlaybackSession by lazyLivePlaybackSession

        /** Stops it if it was ever used, without building a player just to stop it. */
        fun stopLiveVideo() {
            if (lazyLivePlaybackSession.isInitialized()) livePlaybackSession.stop()
        }

        /** The stations the viewer may see. */
        val radioStations: app.opentv.radio.RadioStations by lazy {
            app.opentv.radio.RadioStations(catalogRepository, settings, scope)
        }

        /** The sport in the guide. */
        val sports: app.opentv.sports.SportsGuide by lazy {
            app.opentv.sports.SportsGuide(database.programmes(), database.channels(), catalogRepository, settings, scope)
        }

        /** The radio. It plays on behind every screen, and with another app in front. */
        val radio: app.opentv.radio.RadioSession by lazy {
            val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            app.opentv.radio.RadioSession(
                scope = main,
                host = app.opentv.radio.AppRadioHost(appContext, this),
                focus = SpeakerFocus(appContext, C.AUDIO_CONTENT_TYPE_MUSIC),
                newEngine = { app.opentv.radio.StreamRadioEngine(appContext, main, streamingHttpClient) },
            ).also { app.opentv.player.VideoStarting.listener = it::stop }
        }

        /** Sending what's playing to a Chromecast or Google TV on the same Wi-Fi. */
        val castManager: app.opentv.cast.CastManager by lazy { app.opentv.cast.CastManager(appContext, streamingHttpClient, look = settings.subtitleLook) }

        val xtreamApi: XtreamApi by lazy { XtreamApi(httpClient, serversInUse = settings.serversInUse) }

        /** Stalker / Ministra portal client (MAC handshake + create_link). */
        val stalkerApi: StalkerApi by lazy { StalkerApi(httpClient) }

        /** Neutral Stremio add-on protocol client. Talks only to user-added manifest URLs. */
        val stremioClient: StremioClient by lazy { StremioClient(httpClient) }

        /** The Stremio add-ons the user set up. */
        val addons: app.opentv.data.repo.Addons by lazy {
            app.opentv.data.repo.Addons(settings, stremioClient, java.io.File(appContext.filesDir, "addons"), scope)
        }

        /** Plex, Jellyfin and Emby servers the user signed in to. */
        val mediaServers: MediaServers by lazy {
            MediaServers(
                db = database,
                notes = serverNotes,
                plex = debugAddress("debug_plex_tv")?.let { PlexApi(httpClient, serverDevice, it, it) } ?: PlexApi(httpClient, serverDevice),
                jellyfin = JellyfinApi(httpClient, serverDevice) { MissingDecoders.names },
                scope = scope,
            )
        }

        private val serverNotes by lazy { ServerNotes(File(appContext.filesDir, "servers")) }

        val serverLibrary: ServerLibrary by lazy {
            ServerLibrary(
                servers = mediaServers,
                notes = serverNotes,
                categories = database.categories(),
                movies = database.movies(),
                series = database.series(),
                episodes = database.episodes(),
                positions = database.positions(),
                profiles = database.profiles(),
                settings = settings,
            )
        }

        /** Films and shows on Stalker portals. */
        val portalLibrary: PortalLibrary by lazy {
            PortalLibrary(
                api = stalkerApi,
                notes = PortalNotes(File(appContext.filesDir, "portals")),
                categories = database.categories(),
                movies = database.movies(),
                series = database.series(),
                episodes = database.episodes(),
                settings = settings,
            )
        }

        val sourceRepository: SourceRepository by lazy {
            SourceRepository(
                database.sources(), xtreamApi, stalkerApi,
                onEdited = { before, after ->
                    catalogRepository.sourceEdited(before, after)
                    // A backup without logins has brought it back switched off, until its login is typed in.
                    if (after.id in settings.providersWithoutLogin && BackupCodec.hasLogin(after)) {
                        catalogRepository.setSourceEnabled(after.id, true)
                        settings.providersWithoutLogin -= after.id
                    }
                },
                homeDevices = homeDevices,
                defaultName = {
                    appContext.getString(
                        if (it == SourceKind.M3U) R.string.onboarding_default_playlist_name else R.string.onboarding_default_provider_name,
                    )
                },
                openChosen = PlaylistFiles(appContext)::open,
            )
        }

        /** HDHomeRun tuners on the home network. */
        val hdHomeRun: HdHomeRunApi by lazy {
            debugAddress("debug_tuner_guide")?.let { HdHomeRunApi(httpClient, guide = it) } ?: HdHomeRunApi(httpClient)
        }

        /**
         * For trying a debug build without an account anywhere: the address of something on the test
         * network that stands in for a service on the internet, from the preference called [name].
         */
        private fun debugAddress(name: String): String? =
            if (!BuildConfig.DEBUG) null
            else appContext.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE).getString(name, null)?.ifBlank { null }

        val homeDevices: HomeDevices by lazy { HomeDevices(database.sources(), mediaServers.jellyfin, hdHomeRun) }

        val catalogRepository: CatalogRepository by lazy {
            CatalogRepository(
                sourceDao = database.sources(),
                channelDao = database.channels(),
                categoryDao = database.categories(),
                movieDao = database.movies(),
                seriesDao = database.series(),
                episodeDao = database.episodes(),
                positionDao = database.positions(),
                recordingDao = database.recordings(),
                api = xtreamApi,
                stalkerApi = stalkerApi,
                mediaServers = mediaServers,
                serverLibrary = serverLibrary,
                portalLibrary = portalLibrary,
                tuners = hdHomeRun,
                http = httpClient,
                settings = settings,
                addonTitle = { addons.identify(it) },
                onLiveResynced = { epgRepository.runMatcher() },
                onSourceDeleted = { sourceId -> guideUpdates.removeForProvider(sourceId) },
                onEpisodesStored = { sourceId, seriesId -> trakt?.episodesStored(sourceId, seriesId) },
                openChosen = PlaylistFiles(appContext)::open,
            )
        }

        val epgRepository: EpgRepository by lazy {
            EpgRepository(
                programmeDao = ImportProgrammeDao(database),
                feedDao = database.epgFeeds(),
                aliasDao = database.epgAliases(),
                channelDao = database.channels(),
                sourceDao = database.sources(),
                api = xtreamApi,
                http = httpClient,
                settings = settings,
                serverGuide = { source, feedId, from, to ->
                    mediaServers.ask(source) { programmes(it, feedId, from, to) }
                },
                tunerGuide = { hdHomeRun.guideAddress(it) },
                programmeChanges = database.invalidationTracker.createFlow("programmes", "epg_feeds"),
            )
        }

        /** Everything that downloads guides goes through here, so that two updates never run at once. */
        val guideUpdates: GuideUpdates by lazy {
            GuideUpdates(epgRepository, scope) { recordingEngine.rescanSeriesRules() }
        }

        /** Where intros, recaps and end credits are. */
        val skipRepository: app.opentv.data.repo.SkipRepository by lazy {
            app.opentv.data.repo.SkipRepository(
                dao = database.skipMarkers(),
                catalog = catalogRepository,
                introDb = app.opentv.data.remote.IntroDbClient(httpClient),
                settings = settings,
            )
        }

        /** Subtitle files the viewer added, and more from OpenSubtitles. */
        val subtitles: app.opentv.subtitles.Subtitles by lazy {
            app.opentv.subtitles.Subtitles.of(appContext, httpClient, catalogRepository, settings)
        }

        val playbackPositions get() = database.positions()

        /** Watch history shared with trakt.tv. Null in a copy of the app built without an id for it. */
        val trakt: app.opentv.trakt.Trakt? by lazy {
            app.opentv.trakt.TraktConfig.of(appContext)?.let { config ->
                app.opentv.trakt.Trakt(appContext, config, httpClient, database, catalogRepository, scope)
            }
        }

        /** Passes on what is being watched, to anything else that keeps track of it. */
        val watchReporter: app.opentv.player.WatchReporter by lazy {
            app.opentv.player.WatchReporter(
                scope,
                listeners = listOfNotNull(
                    ServerWatchListener(mediaServers, serverLibrary, serverNotes),
                    trakt?.listener,
                ),
            )
        }

        val profiles get() = database.profiles()

        val recordingRepository: RecordingRepository by lazy {
            RecordingRepository(database.recordings(), database.seriesRules())
        }

        val reminderRepository: ReminderRepository by lazy {
            ReminderRepository(database.reminders())
        }

        val downloadRepository: DownloadRepository by lazy {
            DownloadRepository(database.downloads())
        }

        /** Playback diagnostics: what streams actually did on this device, and the tests around it. */
        val diagnostics: app.opentv.diagnostics.DiagnosticsRepository by lazy {
            app.opentv.diagnostics.DiagnosticsRepository(
                context = appContext,
                database = app.opentv.diagnostics.DiagnosticsDatabase.build(appContext),
                channelDao = database.channels(),
                sources = sourceRepository,
                catalog = catalogRepository,
                settings = settings,
                httpClient = streamingHttpClient,
            )
        }

        /** Tests copies of channels in the background so the app can open the one that plays best. */
        val optimizer: app.opentv.diagnostics.StreamOptimizer by lazy {
            app.opentv.diagnostics.StreamOptimizer(
                context = appContext,
                repo = diagnostics,
                channelDao = database.channels(),
                sources = sourceRepository,
                settings = settings,
                busy = kotlinx.coroutines.flow.combine(
                    app.opentv.diagnostics.PlaybackBusy.active,
                    recordingRepository.observeActive(),
                ) { playing, recordings -> playing || recordings.isNotEmpty() },
            )
        }

        val recordingEngine: RecordingEngine by lazy {
            RecordingEngine(
                appContext, recordingRepository, sourceRepository, settings,
                database.channels(), epgRepository,
            )
        }
    }
}

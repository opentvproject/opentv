/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.ServerDevice
import app.opentv.data.remote.server.ServerEvent
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.channel
import app.opentv.server.JellyfinTestServers.Companion.done
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.last
import app.opentv.server.JellyfinTestServers.Companion.list
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.source
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

/** Channels, guide and tuners of a Jellyfin server that has Live TV set up. */
class JellyfinLiveTvTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private val api get() = servers.api

    private fun millis(date: String) = Instant.parse(date).toEpochMilli()

    @Test
    fun `channels and radio stations are listed in the server's order`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call != "GET /LiveTv/Channels") null else list(
                """{"Name":"BBC One","Id":"c1","Type":"TvChannel","ChannelType":"TV","MediaType":"Video","ChannelNumber":"1","ImageTags":{"Primary":"logo"}}""",
                """{"Name":"WNET HD","Id":"c2","Type":"TvChannel","ChannelType":"TV","MediaType":"Video","ChannelNumber":"13.1"}""",
                """{"Name":"Radio 4","Id":"c3","Type":"TvChannel","ChannelType":"Radio","MediaType":"Audio","ChannelNumber":"704"}""",
                """{"Id":"c4","ChannelType":"TV"}""",
            )
        }
        assertThat(api.liveChannels(source(server))).containsExactly(
            Channel(
                sourceId = 7, streamId = "c1", name = "BBC One", categoryId = null, epgChannelId = "c1", number = 1,
                logoUrl = "${server.url}/Items/c1/Images/Primary?maxWidth=400&tag=logo",
                streamUrl = "${server.url}/LiveTv/Channels/c1", cmd = "server:c1", sortIndex = 0, radio = false,
            ),
            Channel(
                sourceId = 7, streamId = "c2", name = "WNET HD", categoryId = null, epgChannelId = "c2", number = 13, numberMinor = 1, logoUrl = null,
                streamUrl = "${server.url}/LiveTv/Channels/c2", cmd = "server:c2", sortIndex = 1, radio = false,
            ),
            Channel(
                sourceId = 7, streamId = "c3", name = "Radio 4", categoryId = null, epgChannelId = "c3", number = 704, logoUrl = null,
                streamUrl = "${server.url}/LiveTv/Channels/c3", cmd = "server:c3", sortIndex = 2, radio = true,
            ),
        ).inOrder()
        assertThat(server.requests.single().query["userId"]).isEqualTo(USER)
    }

    @Test
    fun `no Live TV, or none for this user, is an empty list and not an error`() = runBlocking<Unit> {
        for (answer in listOf(list(), status(403), status(404))) {
            val server = servers.start { _, _ -> answer }
            assertThat(api.liveChannels(source(server))).isEmpty()
            assertThat(api.programmes(source(server), 3, 0, 1)).isEmpty()
        }
        // But a server in trouble must not look like one with no channels.
        val broken = servers.start { _, _ -> status(500) }
        assertThrows(JellyfinException::class.java) { runBlocking { api.liveChannels(source(broken)) } }
    }

    @Test
    fun `the guide is read for the time asked for`() = runBlocking<Unit> {
        val server = servers.start { call, request ->
            if (call != "GET /LiveTv/Programs") return@start null
            // Only so many at a time, whatever is asked for.
            val rows = listOf(
                """{"Name":"News at Ten","Id":"p1","ChannelId":"c1","StartDate":"2026-12-22T22:00:00.0000000Z","EndDate":"2026-12-22T22:30:00.0000000Z",
                    "Overview":"The day's news.","Genres":["News","Factual"],"Type":"Program","ImageTags":{"Primary":"pic"}}""",
                """{"Name":"Doctor Who","Id":"p2","ChannelId":"c1","StartDate":"2026-12-22T22:30:00Z","EndDate":"2026-12-22T23:15:00Z",
                    "EpisodeTitle":"Blink","ParentIndexNumber":3,"IndexNumber":10}""",
                """{"Name":"Doctor Who again","Id":"p3","ChannelId":"c1","StartDate":"2026-12-22T22:30:00Z","EndDate":"2026-12-22T23:15:00Z"}""",
                """{"Name":"Backwards","Id":"p4","ChannelId":"c1","StartDate":"2026-12-22T23:30:00Z","EndDate":"2026-12-22T23:15:00Z"}""",
                """{"Name":"No channel","Id":"p5","StartDate":"2026-12-22T23:30:00Z","EndDate":"2026-12-22T23:45:00Z"}""",
                """{"Name":"Shipping Forecast","Id":"p6","ChannelId":"c3","StartDate":"2026-12-23T00:48:00Z","EndDate":"2026-12-23T01:00:00Z"}""",
            ).drop(request.query.getValue("startIndex").toInt()).take(4)
            list(*rows.toTypedArray(), total = 6)
        }
        val from = millis("2026-12-22T22:10:00Z")
        val to = millis("2026-12-23T04:00:00Z")
        assertThat(api.programmes(source(server), feedId = 3, fromUtcMillis = from, toUtcMillis = to)).containsExactly(
            Programme(
                feedId = 3, epgChannelId = "c1", title = "News at Ten", description = "The day's news.", category = "News",
                startUtcMillis = millis("2026-12-22T22:00:00Z"), endUtcMillis = millis("2026-12-22T22:30:00Z"),
                iconUrl = "${server.url}/Items/p1/Images/Primary?maxWidth=400&tag=pic",
            ),
            Programme(
                feedId = 3, epgChannelId = "c1", title = "Doctor Who", description = "Blink", season = 3, episode = 10,
                startUtcMillis = millis("2026-12-22T22:30:00Z"), endUtcMillis = millis("2026-12-22T23:15:00Z"),
            ),
            Programme(
                feedId = 3, epgChannelId = "c3", title = "Shipping Forecast",
                startUtcMillis = millis("2026-12-23T00:48:00Z"), endUtcMillis = millis("2026-12-23T01:00:00Z"),
            ),
        ).inOrder()
        assertThat(server.requests).hasSize(2)
        assertThat(server.requests.first().query).containsAtLeast(
            "minEndDate", "2026-12-22T22:10:00Z", "maxStartDate", "2026-12-23T04:00:00Z", "sortBy", "StartDate,Name",
        )
    }

    @Test
    fun `what the server marks as sport is filed as sport`() = runBlocking<Unit> {
        fun row(name: String, more: String) =
            """{"Name":"$name","Id":"$name","ChannelId":"$name","StartDate":"2026-12-22T22:00:00Z","EndDate":"2026-12-22T22:30:00Z",$more}"""
        val server = servers.start { call, _ ->
            if (call != "GET /LiveTv/Programs") return@start null
            list(
                row("A match", """"IsSports":true"""),
                row("Another", """"Genres":["Special","Soccer"],"IsSports":true"""),
                row("A film", """"Genres":["Boxing"],"IsSports":true,"IsMovie":true"""),
                row("The headlines", """"Genres":["Current affairs"],"IsSports":true,"IsNews":true"""),
                row("Something else", """"Genres":["Special","Travel"],"IsSports":false"""),
            )
        }
        val programmes = api.programmes(source(server), 3, millis("2026-12-22T20:00:00Z"), millis("2026-12-23T04:00:00Z"))
        assertThat(programmes.associate { it.title to it.category }).containsExactly(
            "A match", "Sports", "Another", "Soccer", "A film", "Boxing", "The headlines", "Current affairs", "Something else", "Special",
        )
    }

    private fun media(container: String = "ts", more: String) = """{"MediaSources":[{"Protocol":"File","Id":"src-1","Container":"$container",
        "IsInfiniteStream":true,"SupportsTranscoding":true,$more}],"PlaySessionId":"play-1"}"""

    private val asBroadcast = """"SupportsDirectPlay":false,"SupportsDirectStream":true,"RequiresOpening":true,"RequiresClosing":true,"LiveStreamId":"tuner_1""""

    private val converted = """"TranscodingSubProtocol":"hls","TranscodingUrl":"/videos/c1/live.m3u8?MediaSourceId=src-1&LiveStreamId=tuner_1&PlaySessionId=play-1&api_key=$TOKEN""""

    private fun tuner(answer: String) = servers.start { call, _ ->
        when (call) {
            "POST /Items/c1/PlaybackInfo" -> json(answer)
            "POST /LiveStreams/Close", "POST /Sessions/Playing", "POST /Sessions/Playing/Stopped" -> done()
            else -> null
        }
    }

    @Test
    fun `a channel is opened and played as it is broadcast`() = runBlocking<Unit> {
        val server = tuner(media(more = asBroadcast))
        val url = api.liveUrl(source(server), channel("c1"))
        assertThat(url).isEqualTo(
            "${server.url}/Videos/c1/stream.ts?static=true&mediaSourceId=src-1&liveStreamId=tuner_1&playSessionId=play-1",
        )
        assertThat(JellyfinApi.sessionId(url!!)).isEqualTo("play-1")
        val asked = server.requests.single().sent
        assertThat(asked.value("AutoOpenLiveStream")).isEqualTo("true")
        assertThat(asked.value("EnableDirectStream")).isEqualTo("true")
        assertThat("IsPlayback" in asked).isFalse()
    }

    @Test
    fun `a channel that comes as HLS is played at the address the server makes for it`() = runBlocking<Unit> {
        val server = tuner(media(container = "hls", more = """"SupportsDirectPlay":true,"SupportsDirectStream":true,"LiveStreamId":"tuner_1",$converted"""))
        assertThat(api.liveUrl(source(server), channel("c1")))
            .isEqualTo("${server.url}/videos/c1/live.m3u8?MediaSourceId=src-1&LiveStreamId=tuner_1&PlaySessionId=play-1")
    }

    @Test
    fun `a channel can be asked for converted`() = runBlocking<Unit> {
        val server = tuner(media(more = "$asBroadcast,$converted"))
        assertThat(api.liveUrl(source(server), channel("c1"), convert = true)).startsWith("${server.url}/videos/c1/live.m3u8?")
        val asked = server.requests.single().sent
        assertThat(asked.value("EnableDirectPlay")).isEqualTo("false")
        assertThat(asked.value("EnableDirectStream")).isEqualTo("false")

        api.report(source(server), "c1", "play-1", ServerEvent.START, 0, 0)
        assertThat(server.last("POST /Sessions/Playing").sent.value("PlayMethod")).isEqualTo("Transcode")
    }

    @Test
    fun `the server is told which kinds of video this device can't show`() = runBlocking<Unit> {
        val phone = JellyfinApi(OkHttpClient(), ServerDevice("Phone", "device-2", "0.16.0")) { setOf("mpeg2video", "hevc") }
        for ((client, codecs) in listOf(phone to "-mpeg2video,hevc", api to null)) {
            val server = tuner(media(more = asBroadcast))
            client.liveUrl(source(server), channel("c1"))
            val plays = server.requests.single().sent.getValue("DeviceProfile").jsonObject.getValue("DirectPlayProfiles").jsonArray.single().jsonObject
            assertThat(plays.value("Container")).isEqualTo("ts,mpegts")
            assertThat(plays.value("VideoCodec")).isEqualTo(codecs)
        }
    }

    @Test
    fun `a radio station is asked for as sound`() = runBlocking<Unit> {
        val server = tuner(media(container = "mp3", more = asBroadcast))
        val station = channel("c1").copy(radio = true)
        assertThat(api.liveUrl(source(server), station)).isEqualTo(
            "${server.url}/Audio/c1/stream.mp3?static=true&mediaSourceId=src-1&liveStreamId=tuner_1&playSessionId=play-1",
        )
        val profile = server.requests.single().sent.getValue("DeviceProfile").jsonObject
        for (kind in listOf("DirectPlayProfiles", "TranscodingProfiles")) {
            assertThat(profile.getValue(kind).jsonArray.single().jsonObject.value("Type")).isEqualTo("Audio")
        }
    }

    @Test
    fun `a server that only says how to open a channel is asked to open it`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /Items/c1/PlaybackInfo" -> json(media(more = """"SupportsDirectStream":true,"RequiresOpening":true,"OpenToken":"open-sesame""""))
                "POST /LiveStreams/Open" -> json(
                    """{"MediaSource":{"Id":"src-2","Container":"mpegts","SupportsDirectStream":true,"RequiresOpening":true,"LiveStreamId":"tuner_2"}}""",
                )
                else -> null
            }
        }
        assertThat(api.liveUrl(source(server), channel("c1"))).isEqualTo(
            "${server.url}/Videos/c1/stream.ts?static=true&mediaSourceId=src-2&liveStreamId=tuner_2&playSessionId=play-1",
        )
        val asked = server.last("POST /LiveStreams/Open").sent
        assertThat(asked.value("OpenToken")).isEqualTo("open-sesame")
        assertThat(asked.value("PlaySessionId")).isEqualTo("play-1")
        assertThat(asked.value("ItemId")).isEqualTo("c1")
        assertThat("DeviceProfile" in asked).isTrue()
    }

    @Test
    fun `a channel that can't be played gives nothing, and its tuner is let go`() = runBlocking<Unit> {
        for (refusal in listOf(
            """{"MediaSources":[],"PlaySessionId":"play-1","ErrorCode":"NoCompatibleStream"}""",
            media(more = """"SupportsDirectStream":true""").dropLast(1) + ""","ErrorCode":"RateLimitExceeded"}""",
            """{"MediaSources":[]}""",
        )) {
            assertThat(api.liveUrl(source(tuner(refusal)), channel("c1"))).isNull()
        }

        val server = tuner(media(container = "hls", more = """"SupportsDirectPlay":false,"SupportsDirectStream":false,"LiveStreamId":"tuner_1""""))
        assertThat(api.liveUrl(source(server), channel("c1"))).isNull()
        assertThat(server.last("POST /LiveStreams/Close").query).containsExactly("liveStreamId", "tuner_1")
    }

    @Test
    fun `when every tuner is busy the message says what is likely wrong`() {
        val server = servers.start { _, _ -> status(500) }
        val failure = assertThrows(JellyfinException::class.java) { runBlocking { api.liveUrl(source(server), channel("c1")) } }
        assertThat(failure).hasMessageThat().isEqualTo("Home couldn't open BBC One. Its tuners may all be in use.")
    }

    @Test
    fun `stopping a channel lets go of the tuner`() = runBlocking<Unit> {
        val server = tuner(media(more = asBroadcast))
        val session = JellyfinApi.sessionId(api.liveUrl(source(server), channel("c1"))!!)!!
        api.report(source(server), "c1", session, ServerEvent.START, 0, 0)
        api.report(source(server), "c1", session, ServerEvent.STOP, 60_000, 0)
        val started = server.last("POST /Sessions/Playing").sent
        assertThat(started.value("LiveStreamId")).isEqualTo("tuner_1")
        assertThat(started.value("MediaSourceId")).isEqualTo("src-1")
        assertThat(started.value("CanSeek")).isEqualTo("false")
        assertThat(started.value("PlayMethod")).isEqualTo("DirectPlay")
        assertThat(server.last("POST /Sessions/Playing/Stopped").sent.value("LiveStreamId")).isEqualTo("tuner_1")
    }

    @Test
    fun `a channel left before it started can be closed by its address alone`() = runBlocking<Unit> {
        val server = tuner(media(more = asBroadcast))
        val url = api.liveUrl(source(server), channel("c1"))!!
        api.closeLive(source(server), url)
        assertThat(server.last("POST /LiveStreams/Close").query).containsExactly("liveStreamId", "tuner_1")

        // Even when it was another run of the app that opened it.
        val later = JellyfinTestServers().api
        later.closeLive(source(server), url)
        assertThat(server.calls().count { it == "POST /LiveStreams/Close" }).isEqualTo(2)

        // And nothing is thrown when there is nothing to close, or nobody to tell.
        api.closeLive(source(server), "http://nas/film.mkv")
        server.close()
        api.closeLive(source(server), url)
    }

    @Test
    fun `closing a converted channel ends the conversion as well`() = runBlocking<Unit> {
        val server = tuner(media(more = "$asBroadcast,$converted"))
        val url = api.liveUrl(source(server), channel("c1"), convert = true)!!
        api.closeLive(source(server), url)
        val stopped = server.last("POST /Sessions/Playing/Stopped").sent
        assertThat(stopped.value("PlaySessionId")).isEqualTo("play-1")
        assertThat(stopped.value("LiveStreamId")).isEqualTo("tuner_1")
        assertThat("POST /LiveStreams/Close" in server.calls()).isFalse()
    }

    @Test
    fun `no live address has the login in it`() = runBlocking<Unit> {
        val secret = """"SupportsDirectPlay":true,"LiveStreamId":"tuner_1","DirectStreamUrl":"http://192.168.1.5:5004/auto/v1?key=$TOKEN&X-Emby-Token=x""""
        val server = tuner(media(more = secret))
        val url = api.liveUrl(source(server), channel("c1"))
        assertThat(url).isEqualTo("http://192.168.1.5:5004/auto/v1")

        // In the path it can't be taken out, so that address isn't used at all.
        val inPath = tuner(media(more = """"SupportsDirectPlay":true,"LiveStreamId":"tuner_1","DirectStreamUrl":"/live/$TOKEN/1.ts""""))
        assertThat(api.liveUrl(source(inPath), channel("c1"))).startsWith("${inPath.url}/Videos/c1/stream.ts?static=true")
    }

    private fun FakeHttpServer.Request.isAuthorised() = headers["authorization"].orEmpty().contains(TOKEN)

    @Test
    fun `the token goes with every Live TV request`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call.startsWith("GET")) list() else json(media(more = asBroadcast)) }
        api.liveChannels(source(server))
        api.programmes(source(server), 3, 0, 1)
        api.liveUrl(source(server), channel("c1"))
        assertThat(server.requests).hasSize(3)
        assertThat(server.requests.all { it.isAuthorised() }).isTrue()
    }
}

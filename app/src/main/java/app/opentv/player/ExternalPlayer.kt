/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.shownName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hands a live channel, film or episode to another installed player (VLC, MX Player, Just Player…).
 *
 * Shared by the channel menu's "Open in external player" and the "Play channels in an external
 * player" setting, so both resolve the stream the same way — including a Stalker portal's
 * per-play `create_link`, which the stored placeholder URL alone can't play.
 */
object ExternalPlayer {

    /**
     * @param chooser true always asks which app to use (the menu entry); false lets Android use
     *   the user's default video player, asking only the first time (the "always external" setting).
     */
    suspend fun play(context: Context, channel: Channel, chooser: Boolean) {
        val graph = ServiceLocator.get(context)
        // Another app can't ask for the parental PIN, so a locked channel (issue #126) stays here.
        if (graph.settings.needsPin(channel)) {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, R.string.channel_locked_elsewhere, Toast.LENGTH_LONG).show()
            }
            return
        }
        // Before the channel is opened: a server with one tuner can't while the radio has it.
        withContext(Dispatchers.Main) { VideoStarting.announce() }
        val source = graph.sourceRepository.byId(channel.sourceId)
        val address = try {
            // The other app can't go on with another server by itself.
            source?.let { graph.xtreamApi.servers.check(it) }
            graph.catalogRepository.resolvePlaybackUrl(channel, source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, e.message ?: PlaybackErrors.notOpened(), Toast.LENGTH_LONG).show()
            }
            return
        }
        // Until the viewer is back (see [returned]): nothing says when the other app has finished.
        StreamsInUse.set(this, address)
        launch(
            context,
            raw = graph.addressLogin.withLogin(graph.mediaServers.withLogin(address)),
            title = channel.shownName,
            defaultUserAgent = source?.userAgent ?: Source.DEFAULT_USER_AGENT,
            chooserTitle = if (chooser) context.getString(R.string.guide_play_channel_with) else null,
        )
    }

    /** The viewer is back in OpenTV, so whatever the other app was playing is over. */
    fun returned() = StreamsInUse.set(this, null)

    /**
     * Opens a film or episode in another app. Always asks which, like the channel menu entry.
     * [startMs] (when above 0) asks it to start there, so a film handed over from OpenTV's own
     * player carries on where it was in players that read the `position` extra (VLC); others start
     * from the beginning.
     */
    fun playVod(context: Context, url: String, title: String, userAgent: String, startMs: Long = 0L) {
        val graph = ServiceLocator.get(context)
        graph.scope.launch(Dispatchers.Main) {
            val address = try {
                graph.catalogRepository.playable(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: PlaybackErrors.notOpened(), Toast.LENGTH_LONG).show()
                return@launch
            }
            val withLogin = graph.addressLogin.withLogin(graph.mediaServers.withLogin(address))
            launch(context, withLogin, title, userAgent, context.getString(R.string.vod_play_with), startMs)
        }
    }

    private fun launch(
        context: Context,
        raw: String,
        title: String,
        defaultUserAgent: String,
        chooserTitle: String?,
        startMs: Long = 0L,
    ) {
        VideoStarting.announce()
        val spec = StreamSpec.parse(raw)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(spec.url), "video/*")
            putExtra("title", title)
            // MX Player / VLC read headers from this extra as name, value, name, value…
            val headers = spec.requestHeaders(defaultUserAgent)
            putExtra("headers", headers.flatMap { (k, v) -> listOf(k, v) }.toTypedArray())
            // VLC's documented start position, in milliseconds. Apps that don't know it ignore it.
            if (startMs > 0) putExtra("position", startMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launch = if (chooserTitle != null) {
            Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            intent
        }
        runCatching { context.startActivity(launch) }.onFailure {
            Toast.makeText(context, context.getString(R.string.guide_no_external_player), Toast.LENGTH_SHORT).show()
        }
    }
}

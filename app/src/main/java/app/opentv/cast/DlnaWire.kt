/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.util.Xml
import java.io.IOException
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser

/** Where a DLNA television takes its orders, and what it says it plays. */
data class DlnaControls(
    /** What to play, and play, pause, stop and seek. */
    val transport: Service,
    /** The volume. */
    val rendering: Service? = null,
    /** The kinds of file it plays, under its own names for them: `video/mpeg`, `video/x-mkv`… */
    val types: List<String> = emptyList(),
) {
    /** One of its services. Every order repeats its [type], which has the version in it. */
    data class Service(val type: String, val url: String)

    /**
     * What this television calls [type]. The makers never agreed on names for anything but MP4, and
     * some of them refuse a file under a name that isn't on their list.
     */
    fun nameFor(type: String): String {
        val names = SAME.firstOrNull { type in it } ?: return type
        return names.firstOrNull { it in types } ?: names.first()
    }

    private companion object {
        /** Different names for one thing, the usual one first. */
        val SAME = listOf(
            // DLNA's own name for a transport stream, which it shares with the older MPEG files.
            listOf("video/mpeg", "video/mp2t", "video/vnd.dlna.mpeg-tts"),
            listOf("video/x-matroska", "video/x-mkv", "video/matroska"),
            listOf("video/x-msvideo", "video/avi", "video/x-avi", "video/msvideo", "video/divx", "video/x-divx"),
            listOf("audio/mpeg", "audio/mp3", "audio/x-mp3"),
            listOf("audio/aac", "audio/vnd.dlna.adts", "audio/x-aac", "audio/aacp"),
        )
    }
}

/** An XML message as a tree. Prefixes are left off the names: every maker has its own. */
internal class XmlNode(val name: String) {
    val children = ArrayList<XmlNode>()
    var text = ""
        private set

    fun child(name: String): XmlNode? = children.firstOrNull { it.name == name }

    /** The text of the child called [name], or null if there is none or nothing in it. */
    fun textOf(name: String): String? = child(name)?.text?.trim()?.takeIf { it.isNotEmpty() }

    /** This and everything in it. */
    fun all(): Sequence<XmlNode> = sequence {
        yield(this@XmlNode)
        for (child in children) yieldAll(child.all())
    }

    companion object {
        /** Null for what isn't XML. Televisions send some that nearly is, which is taken as it was meant. */
        fun parse(xml: String): XmlNode? {
            val open = ArrayDeque<XmlNode>()
            var root: XmlNode? = null
            try {
                val parser = Xml.newPullParser()
                runCatching { parser.setFeature(Xml.FEATURE_RELAXED, true) }
                // Some begin with an empty line, or end with a zero.
                parser.setInput(xml.trim { it <= ' ' || it == '\uFEFF' }.reader())
                while (true) {
                    when (parser.next()) {
                        XmlPullParser.START_TAG -> {
                            if (open.size >= MOST_DEPTH) return null
                            val node = XmlNode(parser.name.substringAfter(':'))
                            open.lastOrNull()?.children?.add(node)
                            if (root == null) root = node
                            open.addLast(node)
                        }
                        XmlPullParser.TEXT -> open.lastOrNull()?.let { it.text += parser.text.orEmpty() }
                        XmlPullParser.END_TAG -> open.removeLastOrNull()
                        XmlPullParser.END_DOCUMENT -> return root
                    }
                }
            } catch (_: Exception) {
                // What came before the mistake may be all that is wanted.
                return root
            }
        }

        private const val MOST_DEPTH = 40
    }
}

/** What a television tells about itself at the address that it gives in answer to a search. */
internal class DlnaDescription(
    /** The television's own number for itself, the same every time. */
    val id: String,
    val name: String,
    val model: String?,
    val transport: DlnaControls.Service,
    val rendering: DlnaControls.Service?,
    /** Where to ask what it plays. */
    val connections: DlnaControls.Service?,
) {
    companion object {
        /** Null for something that doesn't play what it is told to. */
        fun read(xml: String, from: String): DlnaDescription? {
            val root = XmlNode.parse(xml) ?: return null
            val base = (root.textOf("URLBase") ?: from).toHttpUrlOrNull() ?: from.toHttpUrlOrNull() ?: return null
            // It may be one of several things in a box.
            val renderer = root.all().firstOrNull { it.name == "device" && ":device:MediaRenderer:" in it.textOf("deviceType").orEmpty() } ?: return null
            val services = renderer.child("serviceList")?.children.orEmpty()
            fun service(kind: String): DlnaControls.Service? {
                val found = services.firstOrNull { ":service:$kind:" in it.textOf("serviceType").orEmpty() } ?: return null
                val url = base.resolve(found.textOf("controlURL") ?: return null) ?: return null
                // Orders only go to the television itself.
                if (url.host != from.toHttpUrlOrNull()?.host) return null
                return DlnaControls.Service(found.textOf("serviceType")!!, url.toString())
            }
            return DlnaDescription(
                id = renderer.textOf("UDN") ?: from,
                name = renderer.textOf("friendlyName") ?: base.host,
                model = listOfNotNull(renderer.textOf("manufacturer"), renderer.textOf("modelName"))
                    .joinToString(" ").takeIf { it.isNotBlank() && it.lowercase() !in NO_MODEL },
                transport = service("AVTransport") ?: return null,
                rendering = service("RenderingControl"),
                connections = service("ConnectionManager"),
            )
        }

        /** What some makers write where the model should be. */
        private val NO_MODEL = setOf("renderer", "media renderer", "mediarenderer", "dmr", "smart tv", "tv")
    }
}

/** The kinds of file in a television's own list, `http-get:*:video/mp4:DLNA.ORG_PN=…,http-get:*:…`. */
internal fun dlnaTypes(sink: String): List<String> = sink.split(',').mapNotNull { entry ->
    val parts = entry.trim().split(':', limit = 4)
    // Speakers have entries of their own kind, with a protocol that isn't this one.
    parts.getOrNull(2)?.trim()?.lowercase()?.substringBefore(';')?.takeIf { parts[0].equals("http-get", ignoreCase = true) && it.isNotEmpty() }
}.distinct()

/** It has a screen, or says that it takes everything. */
internal fun playsVideo(types: List<String>): Boolean = types.any { it.startsWith("video/") || it == "*" }

/** How orders to a television are written, and its answers read. */
internal object Soap {
    /** A television has understood an order and can't or won't carry it out. */
    class Fault(val code: Int, message: String?) : IOException("The TV answered $code ${message.orEmpty()}".trim())

    fun order(service: String, action: String, arguments: List<Pair<String, String>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
        append("<u:").append(action).append(" xmlns:u=\"").append(service).append("\">")
        for ((name, value) in arguments) append('<').append(name).append('>').append(escape(value)).append("</").append(name).append('>')
        append("</u:").append(action).append("></s:Body></s:Envelope>")
    }

    /** What came back, by name. Throws a [Fault] if that is a refusal. */
    fun answer(xml: String, action: String): Map<String, String> {
        val root = XmlNode.parse(xml)
        root?.all()?.firstOrNull { it.name == "Fault" }?.let { throw fault(it, 500) }
        val answer = root?.all()?.firstOrNull { it.name == action + "Response" } ?: return emptyMap()
        return answer.children.associate { it.name to it.text.trim() }
    }

    fun refusal(xml: String, code: Int): Fault = fault(XmlNode.parse(xml), code)

    private fun fault(node: XmlNode?, otherwise: Int): Fault {
        val error = node?.all()?.firstOrNull { it.name == "UPnPError" }
        return Fault(error?.textOf("errorCode")?.toIntOrNull() ?: otherwise, error?.textOf("errorDescription"))
    }

    fun escape(text: String): String = buildString(text.length + 16) {
        for (c in text) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c < ' ' && c != '\n' && c != '\t' -> Unit
            else -> append(c)
        }
    }
}

/** How a television is told about what it is to play. */
internal object Didl {
    /**
     * What can be done with it: whether any part can be asked for, and that it is to be played as it
     * comes in. The same words go with the stream itself.
     */
    fun features(seekable: Boolean): String =
        "DLNA.ORG_OP=${if (seekable) "01" else "00"};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

    fun describe(media: CastMedia): String {
        val kind = if (media.contentType.startsWith("audio/")) "object.item.audioItem.musicTrack" else "object.item.videoItem"
        val lasts = media.lengthSeconds?.takeIf { !media.live }?.let { " duration=\"${clock(it - media.fromSeconds)}\"" }.orEmpty()
        // There is no one way to go with a film for subtitles. Each maker looks for them in a place of its own.
        val text = media.texts.firstOrNull { it.number == media.textOn }?.let { Soap.escape(it.url) }
        val names = if (text == null) "" else " xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\""
        // Samsung's.
        val captions = if (text == null) "" else
            "<sec:CaptionInfo sec:type=\"srt\">$text</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">$text</sec:CaptionInfoEx>"
        // LG's.
        val beside = if (text == null) "" else " pv:subtitleFileType=\"SRT\" pv:subtitleFileUri=\"$text\""
        val file = if (text == null) "" else "<res protocolInfo=\"http-get:*:text/srt:*\">$text</res>"
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"" +
            " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"$names>" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${Soap.escape(media.title.ifBlank { "OpenTV" })}</dc:title>" +
            "<upnp:class>$kind</upnp:class>$captions" +
            "<res protocolInfo=\"http-get:*:${media.contentType}:${features(media.seekable)}\"$lasts$beside>${Soap.escape(media.url)}</res>$file" +
            "</item></DIDL-Lite>"
    }

    /** A place in a film, as televisions write it. */
    fun clock(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d:%02d", total / 3600, total % 3600 / 60, total % 60)
    }

    /** The same read back. Null where a television writes `NOT_IMPLEMENTED`, or nothing. */
    fun seconds(clock: String?): Double? {
        val parts = clock?.trim()?.split(':') ?: return null
        if (parts.size != 3) return null
        val (h, m, s) = parts.map { it.toDoubleOrNull() ?: return null }
        return (h * 3600 + m * 60 + s).takeIf { it >= 0 }
    }
}

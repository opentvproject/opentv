/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.portal

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import java.io.Closeable
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A Stalker portal with films and shows. There are three sorts of them, which keep shows in three
 * different ways, and every one of them is answered here with the words of the real thing.
 */
class FakePortal(var sort: Sort) : Closeable {

    enum class Sort {
        /** Stalker 4: a show is a film with the numbers of its episodes. */
        OLD,

        /** Ministra 5: seasons, episodes and files to go through. */
        NEW,

        /** What provider panels imitate: shows in a list of their own, episodes by number. */
        PANEL,
    }

    class Title(
        val id: Int,
        val name: String,
        val category: String,
        /** For a show: how many episodes each season has. Season 0 is for specials. */
        val seasons: Map<Int, Int> = emptyMap(),
        val more: Map<String, Any?> = emptyMap(),
    )

    /** Newest first, as a portal lists them. */
    val titles = ArrayList<Title>()
    val categories = linkedMapOf("*" to "All", "coming_soon" to "Coming soon", "1" to "Action", "2" to "Drama", "3" to "Empty")
    var pageSize = 14

    /** Pages of the films' list, or of the shows', that it won't give. */
    var brokenPages = emptySet<Int>()

    /** Has the same page for every number, as some panels do for shows. */
    var samePage = false

    /** What it says instead of giving a link. */
    var refusal: String? = null
    var advert = false
    var subtitles = false
    private var links = 0

    private val server = FakeHttpServer(::answer)
    val url get() = server.url
    val source by lazy { Source(id = 5, name = "Portal", kind = SourceKind.STALKER, url = url, macAddress = "00:1A:79:00:00:01") }

    /** What was asked, without the introductions. */
    val asked: List<String>
        get() = server.requests.filter { it.query["type"] != "stb" }.map { r ->
            listOf("type", "action", "category", "p", "movie_id", "season_id", "episode_id", "search", "cmd", "series")
                .mapNotNull { key -> r.query[key]?.takeIf { it.isNotEmpty() } }.joinToString(" ")
        }
    val pagesAsked: List<Int> get() = server.requests.filter { "movie_id" !in it.query && "search" !in it.query }.mapNotNull { it.query["p"]?.toInt() }
    val handshakes: Int get() = server.requests.count { it.query["action"] == "handshake" }

    fun forgetWhatWasAsked() = server.requests.clear()
    override fun close() = server.close()

    private fun answer(request: FakeHttpServer.Request): FakeHttpServer.Response {
        val q = request.query
        val js: Any? = when (q["action"]) {
            "handshake" -> mapOf("token" to "t1")
            "get_profile" -> mapOf("id" to 1)
            "get_categories" -> if (known(q["type"])) categories.map { (id, title) -> mapOf("id" to id, "title" to title, "censored" to 0) } else return NOTHING
            "get_ordered_list" -> if (known(q["type"])) list(q) ?: return NOTHING else return NOTHING
            "create_link" -> link(q)
            else -> return NOTHING
        }
        return FakeHttpServer.Response(200, JsonObject(mapOf("js" to js.json())).toString())
    }

    private fun known(type: String?) = titles.isNotEmpty() && (type == "vod" || type == "series" && sort == Sort.PANEL)

    private fun list(q: Map<String, String>): Any? {
        val page = q["p"]?.toInt() ?: 1
        val within = q["movie_id"]?.toInt()?.let { id -> titles.first { it.id == id } }
        if (within != null && sort != Sort.OLD) {
            val inside = if (sort == Sort.NEW) inside(within, q["season_id"]!!.toInt(), q["episode_id"]!!.toInt()) else seasonsOf(within)
            return page(inside, page)
        }
        if (page in brokenPages) return null
        val here = titles.filter { title ->
            (q["category"] ?: "*").let { it == "*" || it == title.category } &&
                (q["search"]?.let { it in title.name } ?: true) &&
                (sort != Sort.PANEL || (q["type"] == "series") == title.seasons.isNotEmpty())
        }
        return page(here.map(::entry), if (samePage) 1 else page)
    }

    private fun page(all: List<Map<String, Any?>>, page: Int) = mapOf(
        // One says it as text and the other as a number.
        "total_items" to if (sort == Sort.PANEL) all.size else all.size.toString(),
        "max_page_items" to pageSize,
        "selected_item" to 0,
        "cur_page" to 0,
        "data" to all.drop((page - 1) * pageSize).take(pageSize),
    )

    private fun entry(title: Title): Map<String, Any?> {
        val show = title.seasons.isNotEmpty()
        val common = mapOf(
            "id" to title.id.toString(), "name" to title.name, "o_name" to "", "category_id" to title.category,
            "added" to "2026-12-01 10:00:00", "is_movie" to 1, "time" to if (show) "N/a" else "95", "censored" to 0,
        )
        return common + when (sort) {
            Sort.OLD -> mapOf("series" to if (show) (1..title.seasons.values.sum()).toList() else emptyList<Int>(), "cmd" to "/media/${title.id}.mpg")
            Sort.NEW -> mapOf("series" to emptyList<Int>(), "is_series" to if (show) 1 else 0, "has_files" to if (show) 1 else 0, "cmd" to "/media/${title.id}.mpg")
            Sort.PANEL ->
                if (show) mapOf("series" to emptyList<Int>(), "is_series" to 1, "has_files" to 1, "cmd" to "")
                else mapOf("series" to emptyList<Int>(), "cmd" to packed("""{"type":"movie","stream_id":"${title.id}","target_container":"[\"mkv\"]"}"""))
        } + title.more
    }

    private fun inside(title: Title, season: Int, episode: Int): List<Map<String, Any?>> = when {
        episode > 0 || title.seasons.isEmpty() -> listOf("720", "1080", "2160").mapIndexed { i, lines ->
            val id = maxOf(episode, title.id) * 10 + i
            mapOf("id" to id.toString(), "is_file" to true, "name" to "English / HD ($lines)", "cmd" to "/media/file_$id.mpg")
        }
        season > 0 -> (1..title.seasons.getValue(season - title.id * 100)).map { number ->
            mapOf("id" to (season * 100 + number).toString(), "is_episode" to true, "series_number" to number.toString(), "series_name" to "Part $number", "name" to "Episode $number. Part $number", "cmd" to "")
        }
        else -> title.seasons.keys.map { mapOf("id" to (title.id * 100 + it).toString(), "is_season" to true, "season_number" to it.toString(), "name" to "Season $it", "cmd" to "") }
    }

    private fun seasonsOf(title: Title) = title.seasons.map { (season, count) ->
        mapOf(
            "id" to "${title.id}:$season", "name" to if (season == 0) "Specials" else "Season $season", "series" to (1..count).toList(),
            "cmd" to packed("""{"series_id":${title.id},"season_num":$season,"type":"series"}"""),
        )
    }

    private fun link(q: Map<String, String>): Any {
        refusal?.let { return mapOf("id" to 0, "cmd" to "", "error" to it) }
        val cmd = q.getValue("cmd").let { if (it.startsWith("ey")) String(Base64.getDecoder().decode(it)) else it }
        val link = mapOf(
            "id" to "1", "cmd" to "ffmpeg http://cdn/${cmd.filter { it.isLetterOrDigit() || it == '/' || it == '_' }}/${q["series"]}?play=${++links}", "error" to "",
            "subtitles" to if (subtitles) listOf(mapOf("file" to "http://cdn/one.srt", "lang" to "en"), mapOf("file" to "http://cdn/one.idx", "lang" to "de")) else emptyList(),
        )
        return if (advert) listOf(mapOf("id" to 0, "type" to "ad", "cmd" to "ffmpeg http://ads/1.mp4"), link) else link
    }

    companion object {
        private val NOTHING = FakeHttpServer.Response(200, "", "text/plain")

        fun packed(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())

        private fun Any?.json(): JsonElement = when (this) {
            null -> JsonNull
            is Number -> JsonPrimitive(this)
            is Boolean -> JsonPrimitive(this)
            is Map<*, *> -> JsonObject(entries.associate { (key, value) -> key.toString() to value.json() })
            is Iterable<*> -> JsonArray(map { it.json() })
            else -> JsonPrimitive(toString())
        }
    }
}

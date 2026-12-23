/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/*
 * What goes to and comes from Trakt, named as in its published contracts. Nearly everything read is
 * optional: a field Trakt leaves out one day should cost that field and not the whole answer.
 *
 * None of these is a data class where it holds a code or a token, so none of them can end up in a
 * log through toString().
 */

internal val traktJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

@Serializable
internal class DeviceCode(
    /** Stands for this sign-in. Whoever has it can collect the tokens, so it is never shown. */
    @SerialName("device_code") val deviceCode: String,
    /** What the viewer types in. */
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_url") val address: String,
    @SerialName("expires_in") val expiresInSeconds: Long,
    @SerialName("interval") val intervalSeconds: Long = 5,
)

@Serializable
internal class TokenAnswer(
    @SerialName("access_token") val access: String,
    @SerialName("refresh_token") val refresh: String,
    @SerialName("expires_in") val expiresInSeconds: Long,
)

@Serializable
internal class RefusalAnswer(val error: String? = null)

@Serializable
internal class SettingsAnswer(val user: User = User()) {
    @Serializable
    class User(val username: String? = null, val name: String? = null)
}

@Serializable
internal data class TraktIds(val trakt: Long? = null, val imdb: String? = null, val tmdb: Long? = null) {
    /** False if any number shows that the two are different titles. */
    fun agreesWith(other: TraktIds): Boolean =
        (trakt == null || other.trakt == null || trakt == other.trakt) &&
            (imdb == null || other.imdb == null || imdb == other.imdb) &&
            (tmdb == null || other.tmdb == null || tmdb == other.tmdb)
}

/** A film or a show. [ids] is always sent, if only as `{}`: Trakt then goes by title and year. */
@Serializable
internal data class TraktMedia(val title: String? = null, val year: Int? = null, val ids: TraktIds)

// ---- What has been watched --------------------------------------------------------------------

@Serializable
internal class WatchedMovie(
    @SerialName("last_watched_at") @Serializable(with = Seconds::class) val at: Long? = null,
    val movie: TraktMedia? = null,
)

@Serializable
internal class WatchedShow(
    val show: TraktMedia? = null,
    /** Set by a viewer who has started the show again: what came before no longer counts. */
    @SerialName("reset_at") @Serializable(with = Seconds::class) val resetAt: Long? = null,
    val seasons: List<Season> = emptyList(),
) {
    @Serializable
    class Season(val number: Int = -1, val episodes: List<Episode> = emptyList())

    @Serializable
    class Episode(
        val number: Int = -1,
        @SerialName("last_watched_at") @Serializable(with = Seconds::class) val at: Long? = null,
    )
}

// ---- Adding to the history, and taking out of it ----------------------------------------------

/** Never holds a show without episodes: to Trakt that means every episode there is. */
@Serializable
internal class HistoryBody(val movies: List<Movie> = emptyList(), val shows: List<Show> = emptyList()) {
    @Serializable
    class Movie(
        val title: String?,
        val year: Int?,
        val ids: TraktIds,
        @SerialName("watched_at") val watchedAt: String? = null,
    )

    @Serializable
    class Show(val title: String?, val year: Int?, val ids: TraktIds, val seasons: List<Season>)

    @Serializable
    class Season(val number: Int, val episodes: List<Episode>)

    @Serializable
    class Episode(val number: Int, @SerialName("watched_at") val watchedAt: String? = null)
}

@Serializable
internal class HistoryAnswer(val added: Count = Count()) {
    @Serializable
    class Count(val movies: Int = 0, val episodes: Int = 0)
}

// ---- While playing ----------------------------------------------------------------------------

@Serializable
internal class ScrobbleBody(
    val progress: Double,
    val movie: TraktMedia? = null,
    val show: TraktMedia? = null,
    val episode: Episode? = null,
) {
    @Serializable
    class Episode(val season: Int, val number: Int)
}

@Serializable
internal class ScrobbleReply(
    val action: String? = null,
    @SerialName("watched_at") @Serializable(with = Seconds::class) val watchedAt: Long? = null,
)

// ---- Times ------------------------------------------------------------------------------------

/**
 * Trakt's `2014-10-11T17:00:54.000Z`, kept as seconds since 1970. Written out because a keen
 * viewer's list has tens of thousands of them, and [Instant.parse] is slow on a cheap TV box.
 */
internal object Seconds : KSerializer<Long> {
    override val descriptor = PrimitiveSerialDescriptor("app.opentv.trakt.Seconds", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeString(write(value))
    override fun deserialize(decoder: Decoder): Long = read(decoder.decodeString()) ?: 0

    fun write(seconds: Long): String = Instant.ofEpochSecond(seconds).toString()

    fun read(text: String): Long? = runCatching {
        if (!text.endsWith('Z') || text[4] != '-' || text[10] != 'T' || text[16] != ':') return@runCatching null
        val day = LocalDate.of(text.number(0, 4), text.number(5, 7), text.number(8, 10)).toEpochDay()
        day * 86_400 + text.number(11, 13) * 3_600 + text.number(14, 16) * 60 + text.number(17, 19)
    }.getOrNull() ?: runCatching { Instant.parse(text).epochSecond }.getOrNull()

    private fun String.number(from: Int, to: Int): Int {
        var value = 0
        for (i in from until to) value = value * 10 + (this[i].digitToInt())
        return value
    }
}

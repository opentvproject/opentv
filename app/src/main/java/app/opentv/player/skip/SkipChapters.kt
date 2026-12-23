/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.skip

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.Chapter
import app.opentv.data.model.SkipKind
import java.util.Locale

/** A chapter in a file, as named by whoever made it. */
data class NamedChapter(val title: String, val startMillis: Long, val endMillis: Long?)

/**
 * Finds the intro, recap and end credits among a file's own chapters.
 *
 * Many MKV and MP4 files name them ("Intro", "Recap", "OP", "End Credits"). Names are matched whole,
 * never in part: a scene called "The Opening" or "Ending It" is not an intro. A chapter whose length
 * or place makes no sense for what it is called is ignored — on discs "Opening" is often the entire
 * first scene.
 */
object SkipChapters {

    /** The chapters the player found in what it is playing. */
    @OptIn(UnstableApi::class)
    fun from(tracks: Tracks): List<NamedChapter> = buildList {
        for (group in tracks.groups) for (i in 0 until group.length) {
            val metadata = group.getTrackFormat(i).metadata ?: continue
            for (n in 0 until metadata.length()) {
                val chapter = metadata.get(n) as? Chapter ?: continue
                if (chapter.isHidden || chapter.startTimeMs < 0) continue
                add(
                    NamedChapter(
                        title = chapter.title?.value.orEmpty(),
                        startMillis = chapter.startTimeMs,
                        endMillis = chapter.endTimeMs.takeIf { it != C.TIME_UNSET && it > chapter.startTimeMs },
                    ),
                )
            }
        }
    }.distinct().sortedBy { it.startMillis }

    fun segments(chapters: List<NamedChapter>, durationMillis: Long): List<SkipSegment> {
        if (durationMillis <= 0) return emptyList()
        return chapters.mapIndexedNotNull { index, chapter ->
            val named = kindOf(chapter.title) ?: return@mapIndexedNotNull null
            val start = chapter.startMillis
            // A chapter with no end of its own runs to the next one, or to the end of the file.
            val end = chapter.endMillis ?: chapters.getOrNull(index + 1)?.startMillis ?: durationMillis
            val length = end - start
            // Some languages have one word for the titles at either end.
            val kind = when {
                named == SkipKind.INTRO && start > durationMillis * 6 / 10 -> SkipKind.CREDITS
                named == SkipKind.CREDITS && start < durationMillis * 4 / 10 -> SkipKind.INTRO
                else -> named
            }
            val sensible = when (kind) {
                SkipKind.INTRO -> length <= MAX_INTRO_MILLIS && start < durationMillis / 2
                SkipKind.RECAP -> length <= MAX_RECAP_MILLIS && start < durationMillis / 4
                SkipKind.CREDITS -> true
            }
            if (sensible) SkipSegment(kind, start, end) else null
        }
    }

    internal fun kindOf(title: String): SkipKind? {
        val name = title.lowercase(Locale.ROOT)
            .replace(CHAPTER_NUMBER, "")
            .replace(EDGES, "")
            .replace(SPACES, " ")
        return when {
            name in INTRO -> SkipKind.INTRO
            name in RECAP || RECAP_STARTS.any { name.startsWith(it) } -> SkipKind.RECAP
            name in CREDITS -> SkipKind.CREDITS
            else -> null
        }
    }

    /** "Chapter 2 - ", "03. " and the like in front of the name. */
    private val CHAPTER_NUMBER = Regex("""^\s*(chapter|kapitel|chapitre|capítulo|capitolo)?\s*\d+\s*[-:.)]\s*""")
    private val EDGES = Regex("""^[^\p{L}]+|[^\p{L}]+$""")
    private val SPACES = Regex("""\s+""")

    private val INTRO = setOf(
        "intro", "introduction", "opening", "opening credits", "opening titles", "opening theme", "op",
        "main title", "main titles", "title sequence", "titles", "title card", "theme", "theme song",
        "vorspann", "titelsequenz", "générique", "générique de début", "generique", "introducción",
        "cabecera", "créditos iniciales", "sigla", "sigla iniziale", "titoli di testa", "abertura",
        "créditos iniciais", "openingstitels", "czołówka", "опенинг", "заставка", "вступление",
        "オープニング", "片头", "片頭", "오프닝",
    )
    private val RECAP = setOf(
        "recap", "previously", "rückblick", "résumé", "précédemment", "resumen", "anteriormente",
        "riassunto", "resumo", "samenvatting", "в предыдущих сериях", "あらすじ", "前回のあらすじ", "前情提要",
    )
    private val RECAP_STARTS = listOf("previously on ", "was bisher geschah", "en episodios anteriores")
    private val CREDITS = setOf(
        "credits", "end credits", "closing credits", "end titles", "ending", "ending credits", "ending theme",
        "ed", "outro", "abspann", "nachspann", "générique de fin", "generique de fin", "créditos",
        "créditos finales", "sigla finale", "titoli di coda", "encerramento", "créditos finais", "aftiteling",
        "napisy końcowe", "эндинг", "титры", "エンディング", "片尾", "엔딩",
    )

    /** Longer than the longest title sequences; past this it is a scene. */
    private const val MAX_INTRO_MILLIS = 210_000L
    private const val MAX_RECAP_MILLIS = 300_000L
}

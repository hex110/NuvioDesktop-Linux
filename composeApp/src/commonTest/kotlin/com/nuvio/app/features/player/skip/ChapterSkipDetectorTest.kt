package com.nuvio.app.features.player.skip

import com.nuvio.app.features.player.PlayerChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChapterSkipDetectorTest {

    @Test
    fun returnsAnIntroIntervalForAnExplicitIntroChapter() {
        val intervals = ChapterSkipDetector.findIntervals(
            listOf(
                PlayerChapter(0.0, "Intro"),
                PlayerChapter(72.5, "Episode"),
            ),
        )

        assertEquals(
            listOf(SkipInterval(0.0, 72.5, "intro", "chapters")),
            intervals,
        )
    }

    @Test
    fun rejectsAmbiguousOrUnsafeChapterSpans() {
        val intervals = ChapterSkipDetector.findIntervals(
            listOf(
                PlayerChapter(0.0, "Opening scene"),
                PlayerChapter(45.0, "Intro"),
                PlayerChapter(400.0, "Main story"),
            ),
        )

        assertTrue(intervals.isEmpty())
    }

    @Test
    fun treatsAnOpeningMarkerAfterZeroAsTheEndOfTheOpening() {
        val intervals = ChapterSkipDetector.findIntervals(
            listOf(
                PlayerChapter(0.0, "Prologue"),
                PlayerChapter(88.0, "Opening"),
                PlayerChapter(640.0, "Part A"),
            ),
        )

        assertEquals(
            listOf(SkipInterval(0.0, 88.0, "intro", "chapters")),
            intervals,
        )
    }

    @Test
    fun returnsAnOutroIntervalForAnExplicitEndingChapter() {
        val intervals = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Episode"),
                PlayerChapter(1_260.0, "Ending"),
            ),
            durationSeconds = 1_350.0,
        )

        assertEquals(
            listOf(SkipInterval(1_260.0, 1_350.0, "outro", "chapters")),
            intervals,
        )
    }

    @Test
    fun preservesChapterOutroWhenCommunityOnlyProvidesAnIntro() {
        val merged = mergeCommunityAndChapterSkipIntervals(
            communityIntervals = listOf(SkipInterval(0.0, 75.0, "intro", "community")),
            chapterIntervals = listOf(
                SkipInterval(0.0, 72.0, "intro", "chapters"),
                SkipInterval(1_260.0, 1_350.0, "outro", "chapters"),
            ),
        )

        assertEquals(
            listOf(
                SkipInterval(0.0, 75.0, "intro", "community"),
                SkipInterval(1_260.0, 1_350.0, "outro", "chapters"),
            ),
            merged,
        )
    }

    @Test
    fun matchesNumberedOpeningAndEndingWithSongTitle() {
        val intervals = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, """Opening 4 - "Bon Voyage!" por Bon-Bon Blanco"""),
                PlayerChapter(111.0, "Parte A"),
                PlayerChapter(619.0, "Parte B"),
                PlayerChapter(1_315.0, """Ending 13 - "Dream ship" por Aiko Ikuta"""),
                PlayerChapter(1_386.0, "Adelanto"),
            ),
            durationSeconds = 1_440.0,
        )

        assertEquals(0.0, intervals.single { it.type == "intro" }.startTime)
        assertEquals(1_315.0, intervals.single { it.type == "outro" }.startTime)
    }

    @Test
    fun matchesOpWithColonSongTitleAndRejectsPlainPhrases() {
        val matched = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Prologue"),
                PlayerChapter(90.0, "OP: Cruel Angel's Thesis"),
                PlayerChapter(180.0, "Episode"),
            ),
            durationSeconds = 1_440.0,
        )
        assertTrue(matched.any { it.type == "intro" })

        val rejected = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Opening Night"),
                PlayerChapter(90.0, "Ending Of The War"),
                PlayerChapter(180.0, "Episode"),
            ),
            durationSeconds = 1_440.0,
        )
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun allowsMovieEndCreditsUpToFifteenMinutesWhileKeepingFourMinuteEdCap() {
        val movieCredits = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Opening Titles"),
                PlayerChapter(5_873.0, "End Credits"),
            ),
            durationSeconds = 6_191.0,
        )
        assertEquals(5_873.0, movieCredits.single { it.type == "outro" }.startTime)

        val tooLongCredits = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Movie"),
                PlayerChapter(5_000.0, "End Credits"),
            ),
            durationSeconds = 6_000.0,
        )
        assertTrue(tooLongCredits.none { it.type == "outro" })

        val tooLongEd = ChapterSkipDetector.findIntervals(
            chapters = listOf(
                PlayerChapter(0.0, "Episode"),
                PlayerChapter(1_100.0, "ED"),
            ),
            durationSeconds = 1_440.0,
        )
        assertTrue(tooLongEd.none { it.type == "outro" })
    }
}

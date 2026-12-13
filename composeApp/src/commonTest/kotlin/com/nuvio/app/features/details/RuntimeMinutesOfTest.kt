package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuntimeMinutesOfTest {
    private fun video(episode: Int, runtime: Int?) =
        MetaVideo(id = "show:1:$episode", title = "Episode $episode", season = 1, episode = episode, runtime = runtime)

    private fun show(runtime: String?) =
        MetaDetails(id = "show", type = "series", name = "Show", runtime = runtime, videos = listOf(video(1, 0), video(2, 58), video(3, null)))

    @Test
    fun `an episode without a length takes the title's`() {
        val meta = show("45 min")
        assertEquals(45, MetaDetailsRepository.runtimeMinutesOf(meta, 1, 1))
        assertEquals(58, MetaDetailsRepository.runtimeMinutesOf(meta, 1, 2))
        assertEquals(45, MetaDetailsRepository.runtimeMinutesOf(meta, 1, 3))
        assertEquals(45, MetaDetailsRepository.runtimeMinutesOf(meta, null, null))
        assertNull(MetaDetailsRepository.runtimeMinutesOf(show(null), 1, 1))
    }
}

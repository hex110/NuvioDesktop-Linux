package com.nuvio.app.features.showcase

import com.nuvio.app.features.home.MetaPreview
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShowcaseTest {
    @AfterTest
    fun tearDown() {
        ShowcaseController.setBlocked(false)
        ShowcaseController.stop("test")
    }

    private fun title(id: String, type: String = "movie") = MetaPreview(id = id, type = type, name = id)

    @Test
    fun `a lap keeps films and shows once each, unseen ones first`() {
        val titles = listOf(
            title("a"), title("b", "series"), title("a"), title("c"), title("ch", "tv"), title("d"),
        )
        val lap = ShowcaseLineup.orderForLap(titles, shownAt = mapOf("movie:a" to 20L, "movie:c" to 10L))
        assertEquals(setOf("b", "d"), lap.take(2).map { it.id }.toSet(), "unseen titles lead")
        assertEquals(listOf("c", "a"), lap.drop(2).map { it.id }, "then the seen ones, longest ago first")
        assertFalse(lap.any { it.type == "tv" }, "only films and shows")
    }

    @Test
    fun `it never starts over the player, and stops when the player opens`() {
        ShowcaseController.setBlocked(true)
        assertFalse(ShowcaseController.start(ShowcaseController.Trigger.Manual))
        assertFalse(ShowcaseController.active.value)

        ShowcaseController.setBlocked(false)
        assertTrue(ShowcaseController.start(ShowcaseController.Trigger.Idle))
        assertEquals(ShowcaseController.Trigger.Idle, ShowcaseController.trigger)
        ShowcaseController.setBlocked(true)
        assertFalse(ShowcaseController.active.value)
    }
}

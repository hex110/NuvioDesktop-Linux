package com.nuvio.app.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShelfRowGeometryTest {

    @Test
    fun landscapeAndPosterCardsAreDifferentShapesButAHighlightIsNot() {
        assertTrue(ShelfRowGeometry.differentShape(320, 150))
        assertFalse(ShelfRowGeometry.differentShape(150, 156))
        assertFalse(ShelfRowGeometry.differentShape(150, 150))
    }

    @Test
    fun downFromALandscapeCardLandsOnThePosterUnderIt() {
        // Landscape cards 320 wide with 10 between them: the third (index 2) spans 660..980, centre 820.
        val landscapeCentre = 660f + 320 / 2f
        // Posters 150 wide with 10 between: by index Down went to poster 2 (320..470), well to the left.
        val posters = (0 until 8).map { Triple(it, it * 160f, 150) }
        assertEquals(5, ShelfRowGeometry.nearestCard(landscapeCentre, posters))
        // And back up from poster 5 (centre 875): the landscape card it sits under.
        val landscape = (0 until 4).map { Triple(it, it * 330f, 320) }
        assertEquals(2, ShelfRowGeometry.nearestCard(800f + 75f, landscape))
        assertNull(ShelfRowGeometry.nearestCard(10f, emptyList()))
    }
}

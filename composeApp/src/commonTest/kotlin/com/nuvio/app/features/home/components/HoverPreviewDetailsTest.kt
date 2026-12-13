package com.nuvio.app.features.home.components

import com.nuvio.app.features.home.COLLECTION_HERO_TYPE
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HoverPreviewDetailsTest {
    private val bare = MetaPreview(id = "tt1", type = "movie", name = "Film", banner = "row-banner", releaseInfo = "2026")
    private val found = bare.copy(
        description = "Found text",
        logo = "found-logo",
        banner = "found-banner",
        genres = listOf("Comedy"),
    )

    @Test
    fun looksUpOnlyTitlesMissingADescriptionOrLogo() {
        assertTrue(bare.hoverPreviewLacksDetails())
        assertTrue(bare.copy(description = "Text", logo = " ").hoverPreviewLacksDetails())
        assertFalse(bare.copy(description = "Text", logo = "logo").hoverPreviewLacksDetails())
        assertFalse(bare.copy(type = COLLECTION_HERO_TYPE).hoverPreviewLacksDetails())
    }

    @Test
    fun fillsTheBlanksAndKeepsWhatTheRowGave() {
        val filled = bare.copy(description = "").withHoverPreviewDetails(found)
        assertEquals("Found text", filled.description)
        assertEquals("found-logo", filled.logo)
        assertEquals("row-banner", filled.banner)
        assertEquals(listOf("Comedy"), filled.genres)
        assertEquals("Row text", bare.copy(description = "Row text").withHoverPreviewDetails(found).description)
    }
}

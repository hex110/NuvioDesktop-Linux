package com.nuvio.app.features.home.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class HoverPreviewTrailerAreaTest {
    /** The player's black-bar check measures a 16:9 frame, so the trailer stays 16:9 in a taller picture. */
    @Test
    fun trailerStaysWideInATallerPicture() {
        assertEquals(IntSize(676, 380), trailerAreaIn(500, 380))
        assertEquals(IntSize(480, 270), trailerAreaIn(480, 270))
    }

    private fun trailerAreaIn(width: Int, height: Int): IntSize {
        var size = IntSize.Zero
        val scene = ImageComposeScene(width, height, Density(1f)) {
            Box(Modifier.fillMaxSize().coverAsWidePicture().onSizeChanged { size = it })
        }
        try {
            scene.render()
        } finally {
            scene.close()
        }
        return size
    }
}

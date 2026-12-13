package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsSearchCountsTest {
    @Test
    fun `the sentence holding a count is left out of the search text`() {
        assertEquals("Tests channels at night. One good night keeps it.", withoutCounts("Tests channels at night. One good night keeps it. Now marked dead: %1\$d."))
        assertEquals("夜にテストします。 残ります。", withoutCounts("夜にテストします。残ります。現在：%1\$d。"))
        assertEquals("No counts here.", withoutCounts("No counts here."))
    }
}

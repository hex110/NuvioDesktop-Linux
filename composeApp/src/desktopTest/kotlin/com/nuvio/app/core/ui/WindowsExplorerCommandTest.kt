package com.nuvio.app.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsExplorerCommandTest {

    @Test
    fun keepsSelectFlagSeparateFromQuotedPathWithSpaces() {
        val archive = File("""C:\Users\John Doe\AppData\Local\NuvioHTPC\updates\Nuvio-1.17.0.zip""")

        assertEquals(
            listOf("explorer.exe", "/select,", "\"${archive.absolutePath}\""),
            explorerSelectCommand(archive),
        )
    }

    @Test
    fun quotesSelectedPathContainingCommasWithoutSpaces() {
        val archive = File("""C:\Users\Doe,John\AppData\Local\NuvioHTPC\updates\Nuvio-1.17.0.zip""")

        assertEquals(
            listOf("explorer.exe", "/select,", "\"${archive.absolutePath}\""),
            explorerSelectCommand(archive),
        )
    }

    @Test
    fun quotesFolderPathContainingCommasWithoutSpaces() {
        val dir = File("""C:\Users\Doe,John\AppData\Local\NuvioHTPC\logs""")

        assertEquals(
            listOf("explorer.exe", "\"${dir.absolutePath}\""),
            explorerOpenFolderCommand(dir),
        )
    }
}

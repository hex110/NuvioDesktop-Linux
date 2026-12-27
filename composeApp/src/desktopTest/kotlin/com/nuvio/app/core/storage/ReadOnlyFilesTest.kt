package com.nuvio.app.core.storage

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadOnlyFilesTest {
    private val dir: Path = Files.createTempDirectory("nuvio-readonly")

    private fun setReadOnly(path: Path) {
        Files.setAttribute(path, "dos:readonly", true)
    }

    private fun isReadOnly(path: Path): Boolean = Files.getAttribute(path, "dos:readonly") as Boolean

    @Test
    fun `a store whose file is read-only still saves`() {
        val file = dir.resolve("s.properties")
        val first = DesktopStorage.Store(file, flushDelayMs = 60_000L)
        first.putString("key", "old")
        first.flush()
        setReadOnly(file)

        val store = DesktopStorage.Store(file, flushDelayMs = 60_000L)
        store.putString("key", "new")
        store.flush()

        val written = Properties().also { props -> Files.newInputStream(file).use(props::load) }
        assertEquals("new", written.getProperty("key"))
        assertFalse(isReadOnly(file))
    }

    @Test
    fun `a read-only store can be deleted`() {
        val file = dir.resolve("d.properties")
        val store = DesktopStorage.Store(file, flushDelayMs = 60_000L)
        store.putString("key", "value")
        store.flush()
        setReadOnly(file)

        store.deleteAll()
        assertFalse(Files.exists(file))
    }

    @Test
    fun `a blob whose file is read-only still saves and deletes`() {
        val blob = DesktopBlobFile("cache", directory = { dir })
        blob.write("old")
        setReadOnly(dir.resolve("cache.json"))

        blob.write("new")
        assertEquals("new", blob.read())

        setReadOnly(dir.resolve("cache.json"))
        blob.delete()
        assertFalse(Files.exists(dir.resolve("cache.json")))
    }

    @Test
    fun `sweep clears the top folder and the trees but not other folders`() {
        val top = Files.writeString(dir.resolve("top.properties"), "a=1")
        val account = Files.createDirectories(dir.resolve("accounts/slot/iptv-cache"))
            .resolve("epg.json.gz").also { Files.writeString(it, "x") }
        val image = Files.createDirectories(dir.resolve("image_cache"))
            .resolve("img").also { Files.writeString(it, "x") }
        listOf(top, account, image).forEach(::setReadOnly)

        val cleared = ReadOnlyFiles.sweep(dirs = listOf(dir), trees = listOf(dir.resolve("accounts")))

        assertEquals(2, cleared)
        assertFalse(isReadOnly(top))
        assertFalse(isReadOnly(account))
        assertTrue(isReadOnly(image))
        assertEquals(0, ReadOnlyFiles.sweep(dirs = listOf(dir), trees = listOf(dir.resolve("accounts"))))
        Files.setAttribute(image, "dos:readonly", false)
    }
}

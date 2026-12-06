package com.nuvio.app.features.tmdb

import com.nuvio.app.core.storage.DesktopBlobFile
import com.nuvio.app.core.storage.DesktopStorage
import java.io.InputStream
import java.io.OutputStream

internal actual object TmdbCardCacheStorage {
    // A machine-wide blob file, not a per-account store: TMDB card/season records describe public
    // titles (matching nuvio_image_cache_settings in MACHINE_STORE_NAMES), and a blob avoids
    // holding the whole JSON in memory all session.
    private val blob = DesktopBlobFile(name = "nuvio_tmdb_card_cache", directory = { DesktopStorage.rootDir })

    actual fun <T> read(decode: (InputStream) -> T): T? = blob.readStream(decode)
    actual fun write(encode: (OutputStream) -> Unit) = blob.writeStream(encode)
    actual fun clear() = blob.delete()
}

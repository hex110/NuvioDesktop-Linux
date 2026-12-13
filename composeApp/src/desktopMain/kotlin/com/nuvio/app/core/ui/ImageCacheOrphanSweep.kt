package com.nuvio.app.core.ui

import co.touchlab.kermit.Logger
import coil3.disk.DiskCache
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * Finds artwork files on disk that no cache journal lists, and puts them back in the index.
 *
 * Until 2026-12-06 one unreadable journal line (a journal cut off mid-line at exit, see
 * `CompactImageDiskCache.pendingLines`) reset that cache's whole index while leaving its files on
 * disk: posters, logos and GIFs the user had already loaded came back blank and were downloaded
 * again, and the unlisted copies sat on disk outside the size limit for good. A report on 2026-12-06
 * had the cache drop from 2.2 to 2.1 GB on each restart; the PC this was traced on had 183,000 files
 * against 2,050 listed entries.
 *
 * Runs once per cache folder (a marker file inside it), and again after any open that had to skip
 * journal lines. Only file names are listed; sizes are read only for files that are not listed.
 */
internal object ImageCacheOrphanSweep {

    private val log = Logger.withTag("ImageCacheOrphans")

    /**
     * Sweeps [entryDir], whose entries belong to the cache [owner] names for each 64-character hex
     * key; [caches] is every cache that keeps its entries there.
     */
    fun sweep(
        entryDir: Path,
        caches: List<CompactImageDiskCache>,
        owner: (hex: String) -> CompactImageDiskCache,
    ) {
        runCatching {
            val marker = entryDir.resolve(MarkerFileName)
            val damaged = caches.any { it.journalWasDamaged }
            if (marker.exists() && !damaged) return
            if (!Files.isDirectory(entryDir)) return

            val startedAt = System.nanoTime()
            val orphans = HashMap<CompactImageDiskCache, MutableList<String>>()
            var listed = 0
            Files.newDirectoryStream(entryDir).use { entries ->
                for (path in entries) {
                    // The body file stands for the entry; the metadata file is checked when its size is read.
                    val hex = bodyFileHex(path.fileName.toString()) ?: continue
                    listed++
                    val cache = owner(hex)
                    if (!cache.lists(hex)) orphans.getOrPut(cache) { ArrayList() }.add(hex)
                }
            }
            val found = orphans.values.sumOf { it.size }
            val adopted = orphans.entries.sumOf { (cache, hexes) -> cache.adoptOrphans(hexes) }
            runCatching { Files.write(marker, ByteArray(0)) }
            if (found > 0 || damaged) {
                log.i {
                    "${entryDir.fileName}: $listed entries on disk, $found unlisted, $adopted put back " +
                        "in ${(System.nanoTime() - startedAt) / 1_000_000}ms" + if (damaged) " (journal was damaged)" else ""
                }
            }
        }.onFailure { error -> log.w(error) { "Orphan sweep of $entryDir failed" } }
    }

    /** The key of `<64 hex>.1`, or null for anything else (metadata, temp files, journals). */
    internal fun bodyFileHex(name: String): String? {
        if (name.length != 66 || name[64] != '.' || name[65] != '1') return null
        for (i in 0 until 64) if (name[i] !in HexDigits) return null
        return name.substring(0, 64)
    }

    private const val HexDigits = "0123456789abcdef"
    private const val MarkerFileName = ".nuvio-orphan-sweep-v1"
}

/** Every cache journal's queued lines to disk; for the app's exit, which never shuts the cache down. */
internal fun DiskCache.flushJournals() {
    when (this) {
        is PartitionedImageDiskCache -> flushJournals()
        is ShardedImageDiskCache -> flushJournals()
        is CompactImageDiskCache -> flushJournal()
    }
}

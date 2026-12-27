package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.DosFileAttributes

/**
 * Clears the Windows read-only attribute from the data files.
 *
 * Users have reported settings (API keys among them) resetting on every restart after setting
 * the data folder to read-only in Explorer, which with "apply to subfolders and files" sets the
 * attribute on every file in it. Reading still works, but replacing a read-only file
 * (MoveFileEx), opening it for writing and deleting it fail with access denied, so every save
 * failed and the next launch loaded the old file again. The attribute on a folder does not stop
 * files being created in it, so only files are touched.
 */
internal object ReadOnlyFiles {
    private val log = Logger.withTag("ReadOnlyFiles")

    /** Clears read-only on [path]; true when it was set and is now cleared. */
    fun clear(path: Path): Boolean {
        val view = Files.getFileAttributeView(path, DosFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            ?: return false
        return runCatching {
            if (!view.readAttributes().isReadOnly) return@runCatching false
            view.setReadOnly(false)
            log.i { "cleared read-only on ${path.fileName}" }
            true
        }.getOrDefault(false)
    }

    /**
     * Runs [block]; when it fails with an I/O error and one of [paths] was read-only, clears the
     * attribute and runs it once more. Any other failure is thrown unchanged.
     */
    fun <T> retryClearing(vararg paths: Path, block: () -> T): T =
        try {
            block()
        } catch (error: IOException) {
            // Clear every one, not just the first found: the target and its .tmp can both be set.
            val cleared = paths.map(::clear).any { it }
            if (!cleared) throw error
            block()
        }

    /** Deletes [path] if it exists, clearing read-only first when that is what refused it. */
    fun deleteIfExists(path: Path): Boolean = retryClearing(path) { Files.deleteIfExists(path) }

    /**
     * Clears read-only from the files directly in [dirs] and, for each of [trees], every file below
     * it. Returns how many were cleared. Never throws.
     */
    fun sweep(dirs: List<Path>, trees: List<Path>): Int {
        var cleared = 0
        fun visit(file: Path, attrs: BasicFileAttributes) {
            if (!attrs.isRegularFile) return
            // On Windows the walker's attributes are already DOS attributes: no extra call per file.
            val readOnly = (attrs as? DosFileAttributes)?.isReadOnly
            if (readOnly == false) return
            if (clear(file)) cleared += 1
        }
        dirs.forEach { dir ->
            runCatching {
                Files.newDirectoryStream(dir).use { entries ->
                    entries.forEach { entry ->
                        val attrs = runCatching {
                            Files.readAttributes(entry, DosFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                        }.getOrNull()
                        if (attrs != null) visit(entry, attrs)
                    }
                }
            }
        }
        trees.forEach { root ->
            runCatching {
                if (!Files.isDirectory(root)) return@runCatching
                Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        visit(file, attrs)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                })
            }
        }
        return cleared
    }
}

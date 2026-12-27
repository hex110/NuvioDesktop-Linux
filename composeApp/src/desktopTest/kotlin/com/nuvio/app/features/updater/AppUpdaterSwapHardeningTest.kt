package com.nuvio.app.features.updater

import com.nuvio.app.core.build.PackagedBuildInfo
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdaterSwapHardeningTest {
    private val tempRoots = mutableListOf<File>()

    @AfterTest
    fun cleanUp() {
        tempRoots.forEach { it.deleteRecursively() }
    }

    @Test
    fun `build stamp rejects mismatched version name, version code, or native exe size`() {
        fun props(
            versionName: String = "1.17.1",
            versionCode: String = "30",
            exeSize: String? = "123456",
        ) = Properties().apply {
            setProperty("BUILD_ID", "20261222-120000")
            setProperty("BUILD_TIME", "2026-12-22T12:00:00Z")
            setProperty("CHANNEL", "nightly")
            setProperty("VERSION_NAME", versionName)
            setProperty("VERSION_CODE", versionCode)
            exeSize?.let { setProperty("EXE_SIZE", it) }
        }

        val matching = PackagedBuildInfo.parseBuildInfo(
            props = props(),
            runningVersionName = "1.17.1",
            runningVersionCode = 30,
            runningNativeExeSize = 123456L,
        )
        assertNotNull(matching.build)
        assertNull(matching.mismatchReason)

        val wrongVersion = PackagedBuildInfo.parseBuildInfo(
            props = props(versionName = "1.18.0"),
            runningVersionName = "1.17.1",
            runningVersionCode = 30,
            runningNativeExeSize = 123456L,
        )
        assertNull(wrongVersion.build)
        assertNotNull(wrongVersion.mismatchReason)

        val wrongCode = PackagedBuildInfo.parseBuildInfo(
            props = props(versionCode = "31"),
            runningVersionName = "1.17.1",
            runningVersionCode = 30,
            runningNativeExeSize = 123456L,
        )
        assertNull(wrongCode.build)
        assertNotNull(wrongCode.mismatchReason)

        val wrongExeSize = PackagedBuildInfo.parseBuildInfo(
            props = props(exeSize = "999999"),
            runningVersionName = "1.17.1",
            runningVersionCode = 30,
            runningNativeExeSize = 123456L,
        )
        assertNull(wrongExeSize.build)
        assertNotNull(wrongExeSize.mismatchReason)
    }

    @Test
    fun `isBatchSafe rejects cmd metacharacters and non-ASCII paths`() {
        assertTrue("""C:\Program Files\Nuvio HTPC\updates""".isBatchSafe())
        assertFalse("""C:\Users\A&B\updates""".isBatchSafe())
        assertFalse("""C:\Users\Name(1)\updates""".isBatchSafe())
        assertFalse("""C:\Users\A^B\updates""".isBatchSafe())
        assertFalse("""C:\Users\A|B\updates""".isBatchSafe())
        assertFalse("""C:\Users\A;B\updates""".isBatchSafe())
        assertFalse("""C:\Users\A,B\updates""".isBatchSafe())
        assertFalse("""C:\Users\A=B\updates""".isBatchSafe())
        assertFalse("""C:\Users\José\updates""".isBatchSafe())
        assertFalse("".isBatchSafe())
    }

    @Test
    fun `resolveLauncherExe always returns canonical Nuvio exe inside installRoot`() {
        val dir = tempDir()
        assertEquals(File(dir, "Nuvio.exe"), resolveLauncherExe(dir))
    }

    @Test
    fun `two-phase swap updates binaries, metadata, deletes stale files and archive, and writes ok result`() {
        if (!isWindows()) return

        val install = tempDir("install with spaces").apply {
            touch("Nuvio.exe", "old-exe")
            touch("player_bridge.dll", "old-dll")
            touch("obsolete.dll", "drop-me")
            touch("app/build-info.properties", "BUILD_ID=old\n")
            touch("user-notes.txt", "keep-me")
            touch(installManifestName, "Nuvio.exe\r\nplayer_bridge.dll\r\nobsolete.dll\r\napp\\build-info.properties")
        }
        val workDir = tempDir("work with spaces")
        val staging = File(workDir, "staged").apply {
            mkdirs()
            touch("Nuvio.exe", "new-exe")
            touch("player_bridge.dll", "new-dll")
            touch("brand-new.dll", "added-dll")
            touch("app/build-info.properties", "BUILD_ID=new\n")
        }
        val archive = File(workDir, "Nuvio.zip").apply { writeText("zip-bytes") }
        val newFiles = listOf("Nuvio.exe", "player_bridge.dll", "brand-new.dll", "app\\build-info.properties")
        val layout = prepareTwoPhaseStaging(
            sourceRoot = staging,
            workDir = workDir,
            installRoot = install,
            newFiles = newFiles,
        )
        // Metadata must have been moved out of staging before Phase 1 runs.
        assertFalse(File(staging, "app/build-info.properties").exists())
        assertTrue(File(layout.metaDir, "app/build-info.properties").isFile)
        assertTrue(File(layout.metaDir, installManifestName).isFile)

        val resultFile = File(workDir, "swap-result.properties")
        val logFile = File(workDir, "updater.log")
        val bat = writeHelperScript(
            workDir = workDir,
            pid = 999_999L, // nonexistent PID so waitloop exits immediately
            sourceRoot = staging,
            metaDir = layout.metaDir,
            installRoot = install,
            launcherExe = resolveLauncherExe(install),
            stagingDir = staging,
            backupDir = File(workDir, "rollback-backup"),
            stagedList = layout.stagedFilesList,
            staleList = layout.staleFilesList,
            pidCheckFile = File(workDir, "pidcheck.tmp"),
            resultFile = resultFile,
            logFile = logFile,
            archiveFile = archive,
            binaryFileCount = layout.binaryFileCount,
            totalChangedFileCount = layout.totalChangedFileCount,
            relaunch = false,
            selfDelete = false,
        )

        val exit = runBatch(bat, workDir)
        assertEquals(0, exit, "Helper failed. Log:\n${logFile.takeIf(File::isFile)?.readText()}")

        assertEquals("new-exe", File(install, "Nuvio.exe").readText())
        assertEquals("new-dll", File(install, "player_bridge.dll").readText())
        assertEquals("added-dll", File(install, "brand-new.dll").readText())
        assertEquals("BUILD_ID=new\n", File(install, "app/build-info.properties").readText())
        assertEquals("keep-me", File(install, "user-notes.txt").readText())
        assertFalse(File(install, "obsolete.dll").exists(), "stale file should have been removed")
        assertFalse(archive.exists(), "consumed archive should have been deleted on success")
        assertFalse(staging.exists(), "staging dir should have been cleaned up")

        val resultProps = Properties().apply { resultFile.inputStream().use { load(it) } }
        assertEquals("ok", resultProps.getProperty("status"))
        assertEquals("4", resultProps.getProperty("changed_files"))
    }

    @Test
    fun `phase 1 failure rolls back overwritten and newly added files and leaves old build-info untouched`() {
        if (!isWindows()) return

        val install = tempDir("install rollback").apply {
            touch("Nuvio.exe", "old-exe")
            touch("player_bridge.dll", "old-dll")
            touch("app/build-info.properties", "BUILD_ID=old\n")
            // A directory where the update expects a file forces robocopy mismatch (exit code >= 4)
            // after other files may already have been copied.
            File(this, "z-conflict.dll").mkdirs()
        }
        val workDir = tempDir("work rollback")
        val staging = File(workDir, "staged").apply {
            mkdirs()
            touch("Nuvio.exe", "new-exe")
            touch("player_bridge.dll", "new-dll")
            touch("brand-new.dll", "added-dll")
            touch("z-conflict.dll", "cannot-overwrite-dir")
            touch("app/build-info.properties", "BUILD_ID=new\n")
        }
        val archive = File(workDir, "Nuvio.zip").apply { writeText("keep-on-failure") }
        val newFiles = listOf("Nuvio.exe", "player_bridge.dll", "brand-new.dll", "z-conflict.dll", "app\\build-info.properties")
        val layout = prepareTwoPhaseStaging(
            sourceRoot = staging,
            workDir = workDir,
            installRoot = install,
            newFiles = newFiles,
        )

        val resultFile = File(workDir, "swap-result.properties")
        val logFile = File(workDir, "updater.log")
        val bat = writeHelperScript(
            workDir = workDir,
            pid = 999_999L,
            sourceRoot = staging,
            metaDir = layout.metaDir,
            installRoot = install,
            launcherExe = resolveLauncherExe(install),
            stagingDir = staging,
            backupDir = File(workDir, "rollback-backup"),
            stagedList = layout.stagedFilesList,
            staleList = layout.staleFilesList,
            pidCheckFile = File(workDir, "pidcheck.tmp"),
            resultFile = resultFile,
            logFile = logFile,
            archiveFile = archive,
            binaryFileCount = layout.binaryFileCount,
            totalChangedFileCount = layout.totalChangedFileCount,
            relaunch = false,
            selfDelete = false,
        )

        runBatch(bat, workDir)

        // Rollback must restore the old binary and DLL, remove the newly added file, keep the old
        // build-info.properties intact, preserve the archive for manual fallback, and report failed.
        assertEquals("old-exe", File(install, "Nuvio.exe").readText(), "Nuvio.exe must be rolled back")
        assertEquals("old-dll", File(install, "player_bridge.dll").readText(), "DLL must be rolled back")
        assertEquals("BUILD_ID=old\n", File(install, "app/build-info.properties").readText(), "build-info must remain old")
        assertFalse(File(install, "brand-new.dll").exists(), "newly added file must be removed on rollback")
        assertTrue(archive.isFile, "archive must be preserved when swap fails")

        val resultProps = Properties().apply { resultFile.inputStream().use { load(it) } }
        assertEquals("failed", resultProps.getProperty("status"))
        val reason = resultProps.getProperty("reason").orEmpty()
        assertTrue(
            reason.startsWith("robocopy_phase1_"),
            "Expected Phase 1 robocopy rollback (not backup_failed), got reason='$reason'. Log:\n${logFile.takeIf(File::isFile)?.readText()}",
        )
    }

    @Test
    fun `phase 2 failure rolls back both phase 1 binaries and metadata`() {
        if (!isWindows()) return

        val install = tempDir("install phase2 rollback").apply {
            touch("Nuvio.exe", "old-exe")
            touch("app/build-info.properties", "BUILD_ID=old\n")
            // A directory where install-manifest.txt goes forces Phase 2 robocopy to fail after
            // Phase 1 has already copied Nuvio.exe and Phase 2 may have copied build-info.properties.
            File(this, installManifestName).mkdirs()
        }
        val workDir = tempDir("work phase2 rollback")
        val staging = File(workDir, "staged").apply {
            mkdirs()
            touch("Nuvio.exe", "new-exe")
            touch("brand-new.dll", "added-dll")
            touch("app/build-info.properties", "BUILD_ID=new\n")
        }
        val newFiles = listOf("Nuvio.exe", "brand-new.dll", "app\\build-info.properties")
        val layout = prepareTwoPhaseStaging(
            sourceRoot = staging,
            workDir = workDir,
            installRoot = install,
            newFiles = newFiles,
        )
        val resultFile = File(workDir, "swap-result.properties")
        val logFile = File(workDir, "updater.log")
        val bat = writeHelperScript(
            workDir = workDir,
            pid = 999_999L,
            sourceRoot = staging,
            metaDir = layout.metaDir,
            installRoot = install,
            launcherExe = resolveLauncherExe(install),
            stagingDir = staging,
            backupDir = File(workDir, "rollback-backup"),
            stagedList = layout.stagedFilesList,
            staleList = layout.staleFilesList,
            pidCheckFile = File(workDir, "pidcheck.tmp"),
            resultFile = resultFile,
            logFile = logFile,
            archiveFile = null,
            binaryFileCount = layout.binaryFileCount,
            totalChangedFileCount = layout.totalChangedFileCount,
            relaunch = false,
            selfDelete = false,
        )

        runBatch(bat, workDir)

        assertEquals("old-exe", File(install, "Nuvio.exe").readText(), "Nuvio.exe must be rolled back on Phase 2 failure")
        assertEquals("BUILD_ID=old\n", File(install, "app/build-info.properties").readText(), "build-info must be rolled back on Phase 2 failure")
        assertFalse(File(install, "brand-new.dll").exists(), "newly added file must be removed on Phase 2 rollback")
        val resultProps = Properties().apply { resultFile.inputStream().use { load(it) } }
        assertEquals("failed", resultProps.getProperty("status"))
        assertTrue(
            resultProps.getProperty("reason").orEmpty().startsWith("robocopy_phase2_"),
            "Expected Phase 2 rollback reason, got '${resultProps.getProperty("reason")}'. Log:\n${logFile.takeIf(File::isFile)?.readText()}",
        )
    }

    @Test
    fun `prepareTwoPhaseStaging fails closed on non-batch-safe staged filenames`() {
        val install = tempDir("install unsafe")
        val workDir = tempDir("work unsafe")
        val staging = File(workDir, "staged").apply {
            mkdirs()
            touch("Nuvio.exe", "new-exe")
            touch("bad&name.dll", "unsafe")
        }
        val error = runCatching {
            prepareTwoPhaseStaging(
                sourceRoot = staging,
                workDir = workDir,
                installRoot = install,
                newFiles = listOf("Nuvio.exe", "bad&name.dll"),
            )
        }.exceptionOrNull()
        assertNotNull(error, "Non-batch-safe staged filename must be rejected instead of silently skipped")
    }

    private fun runBatch(bat: File, workDir: File): Int {
        val process = ProcessBuilder("cmd.exe", "/d", "/c", "\"${bat.absolutePath}\"")
            .directory(workDir)
            .redirectErrorStream(true)
            .start()
        val completed = process.waitFor(30, TimeUnit.SECONDS)
        if (!completed) {
            process.destroyForcibly()
            error("Batch helper timed out")
        }
        return process.exitValue()
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")

    private fun tempDir(prefix: String = "updater-swap-test"): File =
        Files.createTempDirectory(prefix.replace(' ', '-')).toFile().also { tempRoots += it }

    private fun File.touch(relative: String, content: String) {
        File(this, relative).apply { parentFile.mkdirs() }.writeText(content)
    }
}

package com.nuvio.app.features.updater

import com.nuvio.app.core.build.AppVersionConfig
import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppVersionPolicy
import com.nuvio.app.core.build.PackagedBuildInfo
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.explorerSelectCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipFile
import nuvio.composeapp.generated.resources.*
import com.nuvio.app.core.i18n.localizedString

private const val updaterPreferencesName = "nuvio_updater"
private const val ignoredTagKey = "ignored_release_tag"
private const val snoozedUntilKey = "update_snoozed_until_ms"
private const val inPlaceApplyKey = "in_place_apply"
private const val updateChannelKey = "update_channel"
private const val installedNightlyIdKey = "installed_nightly_id"
private const val installedNightlyPublishedKey = "installed_nightly_published_at"
private const val pendingNightlySwapKey = "pending_nightly_swap"
private const val lastSeenBuildIdKey = "last_seen_build_id"
private const val autoCheckKey = "auto_check"
private const val swapResultFileName = "swap-result.properties"
private const val fallbackUpdateDirName = ".nuvio-update"
private const val buildInfoRelativePath = "app\\build-info.properties"

private val updaterHttpClient: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(60))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

actual object AppUpdaterPlatform {
    private val store = DesktopStorage.store(updaterPreferencesName)

    private val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)

    // The env var lets a self-built or `gradlew run` build pose as a given release to try the
    // update dialog; packaged releases carry the tag from the build instead.
    actual val installedLinuxRelease: String? =
        if (osName.contains("linux")) {
            (System.getenv("NUVIO_LINUX_RELEASE_TAG") ?: AppVersionConfig.LINUX_RELEASE_TAG)
                .trim()
                .takeIf { it.isNotEmpty() }
        } else {
            null
        }

    actual val isLinux: Boolean = installedLinuxRelease != null

    // On Linux only a build that knows which release it is can be compared with the latest one,
    // so an unversioned self-build is never nagged about an update.
    actual val isSupported: Boolean = osName.contains("win") || isLinux

    actual fun isAutoCheckEnabled(): Boolean = store.getString(autoCheckKey) != "off"

    actual fun setAutoCheckEnabled(enabled: Boolean) {
        store.putString(autoCheckKey, if (enabled) "on" else "off")
    }

    private val usesPacman: Boolean by lazy {
        // Reads pacman's package database instead of spawning `pacman -Qo`: this runs while the
        // dialog composes, and a process launch there stalls the UI thread. An Arch box running
        // the .deb by hand has no such entry and is told the apt way.
        val installed = File("/var/lib/pacman/local").listFiles { file ->
            file.isDirectory && file.name.startsWith("nuvio-htpc")
        }
        installed?.isNotEmpty() == true ||
            (File("/usr/bin/pacman").exists() && !File("/usr/bin/dpkg").exists())
    }

    actual fun preferredLinuxAssetSuffix(): String = if (usesPacman) ".pkg.tar.zst" else ".deb"

    actual fun linuxInstallCommand(assetUrl: String, assetName: String): String =
        if (usesPacman) {
            // Not `pacman -U <url>`: given a URL, pacman also fetches `<url>.sig` and aborts when
            // the release has none. A local file only needs LocalFileSigLevel (Optional by default).
            "curl -fLo /tmp/$assetName $assetUrl && sudo pacman -U /tmp/$assetName"
        } else {
            "curl -fLo /tmp/$assetName $assetUrl && sudo apt install /tmp/$assetName"
        }

    // The package manager the downloaded package goes to, by absolute path: pkexec runs exactly the
    // program it is given and resets PATH.
    private val linuxPackageInstaller: List<String>? by lazy {
        if (usesPacman) {
            File("/usr/bin/pacman").takeIf(File::canExecute)?.let { listOf(it.path, "-U", "--noconfirm") }
        } else {
            File("/usr/bin/apt-get").takeIf(File::canExecute)?.let { listOf(it.path, "install", "-y") }
        }
    }

    private val pkexec: File? by lazy { File("/usr/bin/pkexec").takeIf(File::canExecute) }

    private val sudo: File? by lazy { File("/usr/bin/sudo").takeIf(File::canExecute) }

    // `sudo -A` asks through SUDO_ASKPASS, never on a terminal (the app has none to offer). The
    // variable is often only set in interactive shells, so a desktop-launched app can miss it; a
    // known askpass helper stands in then. With neither, `sudo -A` still runs the PAM stack, so a
    // consent prompt there (hypr-uac and the like) can grant access before any password is asked.
    private val askpassHelper: String? by lazy {
        val fromEnv = listOf("SUDO_ASKPASS", "SSH_ASKPASS").mapNotNull { System.getenv(it) }
        val known = listOf(
            "/usr/bin/ksshaskpass",
            "/usr/lib/ssh/ksshaskpass",
            "/usr/lib/seahorse/ssh-askpass",
            "/usr/lib/ssh/ssh-askpass",
            "/usr/bin/lxqt-openssh-askpass",
            "/usr/lib/ssh/x11-ssh-askpass",
            "/usr/bin/ssh-askpass",
        )
        (fromEnv + known).firstOrNull { it.isNotBlank() && File(it).canExecute() }
    }

    actual val canInstallLinuxPackageInApp: Boolean
        get() = isLinux && linuxPackageInstaller != null && (pkexec != null || sudo != null)

    actual suspend fun installLinuxPackage(path: String): Result<UpdateInstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val installer = checkNotNull(linuxPackageInstaller) { "No package manager to install the update with." }
            val pkg = File(path)
            check(pkg.isFile) { "The downloaded update package is missing." }
            // Read before the install: once the package replaces the launcher, /proc/self/exe
            // names the old, deleted file.
            val launcher = installedLauncher()
            // pacman and apt tell a package file from a package name by the path.
            val command = installer + pkg.absolutePath

            var result = pkexec?.let { runAsRoot(listOf(it.path) + command) }
            // pkexec exits 127 both when no polkit agent could show a prompt (a bare window manager)
            // and when authentication failed: the prompt timed out or the password was refused.
            // Only its message tells them apart. sudo stands in for the missing agent only; after a
            // failed prompt it would just ask again in another window.
            val pkexecRefused = result?.let { it.exitCode == 127 && "Not authorized" in it.output } == true
            val sudoBinary = sudo
            if ((result == null || (result.exitCode == 127 && !pkexecRefused)) && sudoBinary != null) {
                result = runAsRoot(
                    listOf(sudoBinary.path, "-A", "--") + command,
                    environment = askpassHelper?.let { mapOf("SUDO_ASKPASS" to it) }.orEmpty(),
                )
                // sudo exits 1 both for a refused authentication and for a failed install; only
                // its own "sudo: …" lines tell the two apart.
                if (result.exitCode == 1 && result.output.lines().any { it.startsWith("sudo: ") }) {
                    error("Administrator access was not granted. Use the command below instead.")
                }
            }
            checkNotNull(result) { "No way to ask for the administrator password." }
            when (result.exitCode) {
                0 -> Unit
                // pkexec: the prompt was dismissed or the password refused.
                126 -> error("Update cancelled: the password prompt was closed.")
                127 -> if (pkexecRefused) {
                    error("Administrator access was not granted: the password prompt timed out or the password was refused. Use the command below instead.")
                } else {
                    error("No password prompt is available on this desktop. Use the command below instead.")
                }
                else -> error(
                    "The package manager could not install the update (exit ${result.exitCode})." +
                        result.tail.takeIf(String::isNotBlank)?.let { "\n$it" }.orEmpty(),
                )
            }
            updaterLog.i { "Linux package installed: ${pkg.name}" }
            pkg.delete()
            launcher?.let(::relaunchAfterExit)
                ?: updaterLog.w { "No installed launcher to restart; the app will just close." }
            scheduleExit()
            UpdateInstallOutcome.RESTARTING
        }
    }

    private class RootRun(val exitCode: Int, val output: String) {
        val tail: String get() = output.lines().filter(String::isNotBlank).takeLast(3).joinToString("\n")
    }

    private fun runAsRoot(command: List<String>, environment: Map<String, String> = emptyMap()): RootRun {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .apply { environment().putAll(environment) }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        updaterLog.i { "${command.take(3).joinToString(" ")} … exited $exitCode" }
        if (exitCode != 0) updaterLog.w { output.takeLast(4000) }
        return RootRun(exitCode, output)
    }

    /**
     * The jpackage launcher in /opt this process runs from, which the package replaces. Read from
     * /proc/self/exe, which gains a " (deleted)" suffix once the file has been replaced, so it
     * is taken before the install and the suffix is dropped in case it is already there.
     */
    private fun installedLauncher(): String? =
        ProcessHandle.current().info().command().orElse(null)
            ?.removeSuffix(" (deleted)")
            ?.takeIf { it.startsWith("/opt/") }

    /**
     * Starts [launcher] again once this process has exited (the single-instance lock would hand
     * a second copy straight back to us).
     */
    private fun relaunchAfterExit(launcher: String) {
        val pid = ProcessHandle.current().pid()
        val script = "while kill -0 $pid 2>/dev/null; do sleep 0.5; done; " +
            "[ -x \"\$0\" ] && exec \"\$0\""
        ProcessBuilder("/usr/bin/setsid", "-f", "/bin/sh", "-c", script, launcher)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        updaterLog.i { "Restart scheduled: $launcher after pid $pid exits" }
    }

    actual fun getSupportedAbis(): List<String> {
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        return when {
            arch == "aarch64" || arch == "arm64" -> listOf("arm64", "aarch64", "windows", "win")
            arch == "x86" || arch == "i386" || arch == "i686" -> listOf("x86", "i386", "windows", "win")
            arch.contains("64") -> listOf("x64", "x86_64", "amd64", "windows", "win")
            else -> listOf("windows", "win")
        }
    }

    // Stable unless explicitly opted in, so an unreadable or missing value never silently moves
    // someone onto prerelease builds.
    actual fun getUpdateChannel(): UpdateChannel =
        // The fork publishes one kind of release, so there is no nightly to follow.
        if (!isLinux && UpdateChannel.Nightly.name.equals(store.getString(updateChannelKey), ignoreCase = true)) {
            UpdateChannel.Nightly
        } else {
            UpdateChannel.Stable
        }

    actual fun setUpdateChannel(channel: UpdateChannel) {
        store.putString(updateChannelKey, channel.name)
    }

    actual fun getInstalledNightlyBuild(): InstalledNightlyBuild? {
        reconcileInstalledBuild()
        val id = store.getString(installedNightlyIdKey)?.takeIf { it.isNotBlank() } ?: return null
        return InstalledNightlyBuild(
            id = id,
            publishedAt = store.getString(installedNightlyPublishedKey)?.takeIf { it.isNotBlank() },
        )
    }

    actual fun setInstalledNightlyBuild(build: InstalledNightlyBuild?) {
        store.putString(installedNightlyIdKey, build?.id)
        store.putString(installedNightlyPublishedKey, build?.publishedAt)
        // The swap runs after this process exits, so the marker is a claim about a build that is
        // not installed yet. Flag it, and let the next launch confirm it against the build stamp
        // and the swap helper's result file.
        store.putString(pendingNightlySwapKey, if (build != null) "1" else null)
        // Persist synchronously: DesktopStorage coalesces writes for 1.5s, longer than the
        // pre-exit grace window.
        store.flush()
    }

    private var reconciledInstalledBuild = false

    /**
     * Checks the stored nightly marker against the build actually running and any swap-result
     * left by the detached helper, once per process.
     *
     * Driven from [getInstalledNightlyBuild] rather than from startup: everything that reads the
     * marker goes through there, so no launch path can skip it.
     */
    @Synchronized
    private fun reconcileInstalledBuild() {
        if (reconciledInstalledBuild) return
        reconciledInstalledBuild = true
        val swapOutcome = consumeSwapResultOutcome()
        val stampMismatch = PackagedBuildInfo.stampMismatch
        if (stampMismatch) {
            updaterLog.w {
                "Build stamp mismatch detected (${PackagedBuildInfo.stampMismatchReason}); dropping stored nightly marker"
            }
        }
        val decision = decideNightlyMarker(
            hasMarker = !store.getString(installedNightlyIdKey).isNullOrBlank(),
            swapPending = store.getString(pendingNightlySwapKey) == "1",
            runningBuildId = AppVersionPolicy.packagedBuild?.id,
            lastSeenBuildId = store.getString(lastSeenBuildIdKey)?.takeIf { it.isNotBlank() },
            swapOutcome = swapOutcome,
            stampMismatch = stampMismatch,
        )
        var changed = false
        if (!decision.keepMarker) {
            store.putString(installedNightlyIdKey, null)
            store.putString(installedNightlyPublishedKey, null)
            changed = true
        }
        if (decision.clearPending) {
            store.putString(pendingNightlySwapKey, null)
            changed = true
        }
        decision.recordBuildId?.let {
            store.putString(lastSeenBuildIdKey, it)
            changed = true
        }
        if (changed) store.flush()
    }

    actual fun getIgnoredTag(): String? = store.getString(ignoredTagKey)

    actual fun setIgnoredTag(tag: String?) {
        store.putString(ignoredTagKey, tag)
    }

    actual fun getSnoozedUntilMs(): Long? = store.getString(snoozedUntilKey)?.toLongOrNull()

    actual fun setSnoozedUntilMs(epochMs: Long?) {
        store.putString(snoozedUntilKey, epochMs?.toString())
    }

    // Default ON: only an explicit "off" opts back into manual extraction.
    actual fun isInPlaceUpdateEnabled(): Boolean =
        !"off".equals(store.getString(inPlaceApplyKey), ignoreCase = true)

    actual fun setInPlaceUpdateEnabled(enabled: Boolean) {
        store.putString(inPlaceApplyKey, if (enabled) "on" else "off")
    }

    actual suspend fun estimateDownloadBytes(assetUrl: String): Long? = withContext(Dispatchers.IO) {
        if (deltaDisabledThisSession || !isInPlaceUpdateEnabled()) return@withContext null
        val target = inPlaceTarget() ?: return@withContext null
        runCatching {
            val source = HttpZipRangeSource(updaterHttpClient, assetUrl)
            val index = ZipDelta.readIndex(source)
            val plan = ZipDelta.plan(index.entries, target.installRoot, launcherExeName) ?: return@runCatching null
            plan.changedCompressedBytes.takeIf { it <= source.length * deltaMaxShare }
        }.getOrNull()
    }

    actual suspend fun downloadApk(
        assetUrl: String,
        assetName: String,
        expectedSha256: String?,
        expectedSizeBytes: Long?,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (isLinux) {
                require(assetName.endsWith(".deb", ignoreCase = true) || assetName.endsWith(".pkg.tar.zst", ignoreCase = true)) {
                    "This release has no package for this system."
                }
            } else {
                require(assetName.endsWith(".zip", ignoreCase = true)) {
                    localizedString(Res.string.updater_this_portable_build_only_supports_zip)
                }
            }
            // Fail closed. The update is unpacked and run automatically, so an asset with no
            // published digest cannot be checked at all; GitHub has published one for every asset
            // uploaded since mid-2025, so a missing one is itself a sign something is off.
            requireNotNull(expectedSha256?.takeIf { it.isNotBlank() }) {
                localizedString(Res.string.updater_update_refused_github_published_no_sha)
            }
            if (!isLinux) {
                tryDeltaDownload(assetUrl, expectedSizeBytes, onProgress)?.let { marker ->
                    return@runCatching marker.absolutePath
                }
            }

            val safeName = assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val updateDirectory = portableUpdatesDirectory().apply { mkdirs() }
            val destination = File(updateDirectory, safeName)
            val partial = File(updateDirectory, "$safeName.part")
            destination.delete()
            partial.delete()

            val request = HttpRequest.newBuilder(URI.create(assetUrl))
                .timeout(DOWNLOAD_HEADERS_TIMEOUT)
                .header("Accept", "application/octet-stream")
                .GET()
                .build()
            val response = updaterHttpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            check(response.statusCode() in 200..299) {
                response.body().close()
                localizedString(Res.string.updater_download_http_failed, response.statusCode())
            }

            val totalBytes = response.headers().firstValue("Content-Length").orElse(null)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            // Hash while streaming to disk — no re-read of the (potentially large) archive.
            val digest = MessageDigest.getInstance("SHA-256")
            var downloadedBytes = 0L
            var lastProgressEmitNanos = 0L
            StallGuardInputStream(response.body()).use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloadedBytes += read
                        val now = System.nanoTime()
                        if (now - lastProgressEmitNanos >= PROGRESS_THROTTLE_NANOS ||
                            (totalBytes != null && downloadedBytes >= totalBytes)
                        ) {
                            lastProgressEmitNanos = now
                            onProgress(downloadedBytes, totalBytes)
                        }
                    }
                }
            }
            check(downloadedBytes > 0L) { "The downloaded update archive was empty." }

            // Verify integrity against the SHA-256 GitHub published for this asset (fetched over
            // HTTPS from the API). A mismatch means a corrupt or tampered download — never promote
            // it to the ready-to-install location.
            run {
                val actualSha256 = digest.digest().toHexString()
                if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    partial.delete()
                    error(
                        "Update verification failed: the download's SHA-256 did not match the " +
                            "expected checksum. The file was discarded.",
                    )
                }
            }

            if (!partial.renameTo(destination)) {
                partial.copyTo(destination, overwrite = true)
                partial.delete()
            }
            destination.absolutePath
        }
    }

    actual fun canRequestPackageInstalls(): Boolean = true

    actual fun openUnknownSourcesSettings() = Unit

    /**
     * Portable in-place update. The running app cannot overwrite its own locked files
     * (Nuvio.exe, the JVM runtime, mpv/SVP DLLs), so we stage the verified build, hand a
     * detached helper the job of swapping files once we exit, then relaunch. Any precondition
     * we can't satisfy falls back to the original behaviour: reveal the archive so the user can
     * extract it manually.
     */
    actual suspend fun installDownloadedApk(
        path: String,
        onBeforeRestart: (() -> Unit)?,
    ): Result<UpdateInstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val archive = File(path)
            check(archive.isFile) { "The downloaded update archive is missing." }

            if (archive.name == deltaMarkerName) {
                // Only the changed files were downloaded, so there is no archive to reveal: a delta is
                // either swapped in or abandoned, and the retry downloads the whole zip.
                val applied = runCatching { applyDeltaUpdateInPlace(archive, onBeforeRestart) }.getOrElse { error ->
                    updaterLog.w(error) { "Delta update could not be applied" }
                    false
                }
                if (applied) return@runCatching UpdateInstallOutcome.RESTARTING
                deltaDisabledThisSession = true
                archive.delete()
                error("The update could not be applied. Try again to download the full update.")
            }

            if (isInPlaceUpdateEnabled()) {
                val applied = runCatching { applyPortableUpdateInPlace(archive, onBeforeRestart) }.getOrElse { error ->
                    updaterLog.w(error) { "In-place update failed; falling back to manual" }
                    false
                }
                // Helper spawned and app-exit scheduled — the caller shows a "restarting" toast.
                if (applied) return@runCatching UpdateInstallOutcome.RESTARTING
            } else {
                updaterLog.i { "In-place update skipped: disabled by user setting" }
            }

            revealInExplorer(archive)
            UpdateInstallOutcome.REVEALED
        }
    }
}

private const val PROGRESS_THROTTLE_NANOS = 75_000_000L
private const val launcherExeName = "Nuvio.exe"

/** Beside the exe of a build folder; see [inPlaceTarget]. Kept in step with build.gradle.kts. */
private const val devBuildMarkerName = "dev-build"

/**
 * Stages the verified archive and launches a detached transactional helper that swaps the new
 * build in once this process exits, then relaunches. Returns false (without side effects that
 * can't be recovered) whenever a precondition isn't met, so the caller can fall back to manual.
 */
private fun applyPortableUpdateInPlace(archive: File, onBeforeRestart: (() -> Unit)?): Boolean {
    val target = inPlaceTarget(logSkips = true) ?: return false
    val stagingDir = File(target.workDir, "staged")
    deleteRecursively(stagingDir)
    stagingDir.mkdirs()

    extractZip(archive, stagingDir)
    val sourceRoot = locateAppImageRoot(stagingDir) ?: run {
        updaterLog.w { "In-place update skipped: $launcherExeName not found in ${archive.name}" }
        deleteRecursively(stagingDir)
        return false
    }
    val newFiles = sourceRoot.walkTopDown()
        .filter(File::isFile)
        .map { file -> file.relativeTo(sourceRoot).path.replace('/', '\\') }
        .toList()
    launchSwap(
        target = target,
        sourceRoot = sourceRoot,
        stagingDir = stagingDir,
        newFiles = newFiles,
        archiveToClean = archive.takeIf { it.absolutePath.isBatchSafe() },
        onBeforeRestart = onBeforeRestart,
    )
    return true
}

/** Where an in-place swap would write, or null when one isn't possible from this run. */
private class InPlaceTarget(
    val installRoot: File,
    val workDir: File,
    val logFile: File,
    val resultFile: File,
)

/**
 * [logSkips]: say why in the log when there is none. Only the install step asks: the size
 * estimate and the delta download also call this, before anyone has pressed Install, and their
 * copies of the same line read as if the install had already been refused.
 */
private fun inPlaceTarget(logSkips: Boolean = false): InPlaceTarget? {
    fun skipped(reason: () -> String): InPlaceTarget? {
        if (logSkips) updaterLog.i { "In-place update skipped: ${reason()}" }
        return null
    }
    val installRoot = resolveInstallRoot() ?: return skipped { "could not resolve install root" }
    // A build folder (gradlew createNativeDistributable writes this marker; the release zip leaves
    // it out) is never swapped for a downloaded release: it is a stamped nightly, so it is offered
    // updates like any install, and the swap would replace the build under test.
    if (File(installRoot, devBuildMarkerName).isFile) {
        return skipped { "${installRoot.absolutePath} is a development build" }
    }
    if (!installRoot.absolutePath.isBatchSafe()) {
        return skipped { "install path is not batch-safe (installRoot=${installRoot.absolutePath})" }
    }
    if (!isWritable(installRoot)) {
        return skipped { "install folder is not writable (${installRoot.absolutePath})" }
    }
    val appSubdir = File(installRoot, "app")
    if (appSubdir.isDirectory && !isWritable(appSubdir)) {
        return skipped { "install app folder is not writable (${appSubdir.absolutePath})" }
    }

    // Prefer the data folder's updates directory; when that path isn't batch-safe (e.g. a
    // non-ASCII Windows username while Nuvio is installed under C:\Nuvio), stage inside the
    // already-verified install root instead of falling back to manual extraction.
    val updatesDir = portableUpdatesDirectory()
    val workDir = if (updatesDir.absolutePath.isBatchSafe()) {
        updatesDir
    } else {
        File(installRoot, fallbackUpdateDirName)
    }.apply { mkdirs() }
    if (!workDir.absolutePath.isBatchSafe() || !isWritable(workDir)) {
        return skipped { "update staging folder is not usable (${workDir.absolutePath})" }
    }

    val logsDir = DesktopStorage.rootDir.resolve("logs").toFile().apply { mkdirs() }
    val preferredLog = File(logsDir, "updater.log")
    val logFile = if (preferredLog.absolutePath.isBatchSafe()) {
        preferredLog
    } else {
        File(workDir, "apply-update.log")
    }
    val resultFile = File(workDir, swapResultFileName)
    return InPlaceTarget(
        installRoot = installRoot,
        workDir = workDir,
        logFile = logFile,
        resultFile = resultFile,
    )
}

/**
 * Separates metadata (`app\build-info.properties` and `install-manifest.txt`) from the binary
 * payload in [sourceRoot] so the swapper never updates the build stamp until every binary, DLL,
 * and resource file has been copied cleanly.
 */
internal data class PreparedSwapLayout(
    val metaDir: File,
    val stagedFilesList: File,
    val staleFilesList: File,
    val binaryFileCount: Int,
    val totalChangedFileCount: Int,
)

internal fun prepareTwoPhaseStaging(
    sourceRoot: File,
    workDir: File,
    installRoot: File,
    newFiles: List<String>,
): PreparedSwapLayout {
    val metaDir = File(workDir, "staged-meta")
    deleteRecursively(metaDir)
    metaDir.mkdirs()

    val stagedBuildInfo = File(sourceRoot, buildInfoRelativePath.replace('\\', File.separatorChar))
    var movedBuildInfo = false
    if (stagedBuildInfo.isFile) {
        val metaBuildInfo = File(metaDir, buildInfoRelativePath.replace('\\', File.separatorChar))
        metaBuildInfo.parentFile?.mkdirs()
        if (!stagedBuildInfo.renameTo(metaBuildInfo)) {
            stagedBuildInfo.copyTo(metaBuildInfo, overwrite = true)
            stagedBuildInfo.delete()
        }
        movedBuildInfo = true
    }

    val staleFiles = writeInstallManifest(sourceRoot = metaDir, installRoot = installRoot, newFiles = newFiles)
    val staleList = File(workDir, "stale-files.txt").apply {
        writeText(staleFiles.joinToString("\r\n"), Charsets.US_ASCII)
    }

    val rawBinaryFiles = sourceRoot.walkTopDown()
        .filter(File::isFile)
        .map { file -> file.relativeTo(sourceRoot).path.replace('/', '\\') }
        .filter { !it.equals(installManifestName, ignoreCase = true) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
        .toList()
    val unsafeFile = rawBinaryFiles.firstOrNull {
        !it.isBatchSafe() || it.startsWith("\\") || ':' in it || ".." in it.split('\\')
    }
    check(unsafeFile == null) {
        "Staged file path is not safe for batch swap: $unsafeFile"
    }
    val stagedList = File(workDir, "staged-files.txt").apply {
        writeText(rawBinaryFiles.joinToString("\r\n"), Charsets.US_ASCII)
    }

    return PreparedSwapLayout(
        metaDir = metaDir,
        stagedFilesList = stagedList,
        staleFilesList = staleList,
        binaryFileCount = rawBinaryFiles.size,
        totalChangedFileCount = rawBinaryFiles.size + if (movedBuildInfo) 1 else 0,
    )
}

/**
 * Writes the two-phase manifest, backup/rollback helper, and starts it detached before scheduling
 * this process's exit. [newFiles] is every file of the new build, which the stale-file computation
 * needs even when the staged tree is partial.
 */
private fun launchSwap(
    target: InPlaceTarget,
    sourceRoot: File,
    stagingDir: File,
    newFiles: List<String>,
    archiveToClean: File?,
    onBeforeRestart: (() -> Unit)? = null,
) {
    // Remove any stale swap-result from either candidate location before launching the new helper.
    swapResultCandidates().forEach { runCatching { it.delete() } }
    runCatching { target.resultFile.delete() }

    val layout = prepareTwoPhaseStaging(
        sourceRoot = sourceRoot,
        workDir = target.workDir,
        installRoot = target.installRoot,
        newFiles = newFiles,
    )
    val backupDir = File(target.workDir, "rollback-backup")
    val pidCheckFile = File(target.workDir, "pidcheck.tmp")
    val launcherExe = resolveLauncherExe(target.installRoot)
    // Capture descendant PIDs (TorrServer, nuvio-usenet, WebView2, ffmpeg) before starting the
    // helper so it waits for children holding locks in installRoot without waiting on itself.
    val childPids = runCatching {
        ProcessHandle.current().descendants().map { it.pid() }.toList()
    }.getOrDefault(emptyList())

    val batFile = writeHelperScript(
        workDir = target.workDir,
        pid = ProcessHandle.current().pid(),
        childPids = childPids,
        sourceRoot = sourceRoot,
        metaDir = layout.metaDir,
        installRoot = target.installRoot,
        launcherExe = launcherExe,
        stagingDir = stagingDir,
        backupDir = backupDir,
        stagedList = layout.stagedFilesList,
        staleList = layout.staleFilesList,
        pidCheckFile = pidCheckFile,
        resultFile = target.resultFile,
        logFile = target.logFile,
        archiveFile = archiveToClean,
        binaryFileCount = layout.binaryFileCount,
        totalChangedFileCount = layout.totalChangedFileCount,
    )

    // Persist the optimistic nightly marker and clear ignored/snoozed flags BEFORE launching the
    // detached helper and scheduling exit so a busy EDT can never miss recording the pending swap.
    onBeforeRestart?.invoke()

    // Launch minimized and detached: the child cmd outlives our JVM and does the swap post-exit.
    // /d disables Command Processor AutoRun; the inner "cmd /d /c" guarantees a clean exit when
    // the script self-deletes; discarding stdio prevents inherited pipe stalls.
    ProcessBuilder(
        "cmd.exe", "/d", "/c", "start", "Nuvio Update", "/min",
        "cmd.exe", "/d", "/c", "call \"${batFile.absolutePath}\"",
    )
        .directory(target.workDir)
        .redirectInput(ProcessBuilder.Redirect.PIPE)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()

    scheduleExit()
}

private val updaterLog = Logger.withTag("AppUpdater")

/** Name of the file [AppUpdaterPlatform.downloadApk] returns for a staged delta. */
private const val deltaMarkerName = "delta-update.txt"
private const val deltaStagingName = "staged-delta"

/** Above this share of the archive, a delta saves too little to give up the whole-zip SHA-256. */
private const val deltaMaxShare = 0.75

/** Set after a delta fails to apply, so the retry downloads the whole zip. */
@Volatile
private var deltaDisabledThisSession = false

/**
 * Downloads only the files that differ from the installed build (see DeltaUpdate.desktop.kt) and
 * returns a marker listing the new build's files, or null to have the caller download the whole
 * zip. Null whenever the in-place swap couldn't run anyway: the manual fallback needs a full zip.
 */
private fun tryDeltaDownload(
    assetUrl: String,
    expectedSizeBytes: Long?,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File? {
    if (deltaDisabledThisSession || !AppUpdaterPlatform.isInPlaceUpdateEnabled()) return null
    val target = inPlaceTarget() ?: return null
    val stagingDir = File(target.workDir, deltaStagingName)
    return runCatching {
        val source = HttpZipRangeSource(updaterHttpClient, assetUrl)
        // If GitHub replaced the rolling Nightly asset since the update check ran, its length
        // will typically differ — abort the delta and let the full-zip path enforce SHA-256.
        if (expectedSizeBytes != null && expectedSizeBytes > 0L && source.length != expectedSizeBytes) {
            updaterLog.w {
                "Delta update skipped: remote asset size (${source.length}) differs from expected ($expectedSizeBytes)"
            }
            return null
        }
        val index = ZipDelta.readIndex(source)
        val plan = checkNotNull(ZipDelta.plan(index.entries, target.installRoot, launcherExeName)) {
            localizedString(Res.string.updater_no_app_image_in_the_archive)
        }
        updaterLog.i {
            "Delta update: ${plan.changed.size} of ${plan.newFiles.size} files changed, " +
                "${plan.changedCompressedBytes} of ${source.length} bytes"
        }
        if (plan.changedCompressedBytes > source.length * deltaMaxShare) return null

        deleteRecursively(stagingDir)
        stagingDir.mkdirs()
        var lastProgressEmitNanos = 0L
        ZipDelta.fetchChanged(source, index, plan, stagingDir) { downloaded, total ->
            val now = System.nanoTime()
            if (now - lastProgressEmitNanos >= PROGRESS_THROTTLE_NANOS || downloaded >= total) {
                lastProgressEmitNanos = now
                onProgress(downloaded, total.takeIf { it > 0L })
            }
        }
        File(target.workDir, deltaMarkerName).apply {
            writeText(plan.newFiles.joinToString("\r\n"), Charsets.UTF_8)
        }
    }.onFailure { error ->
        updaterLog.w(error) { "Delta update unavailable; downloading the full archive" }
        deleteRecursively(stagingDir)
    }.getOrNull()
}

private fun applyDeltaUpdateInPlace(marker: File, onBeforeRestart: (() -> Unit)?): Boolean {
    val target = inPlaceTarget(logSkips = true) ?: return false
    val stagingDir = File(target.workDir, deltaStagingName)
    if (!stagingDir.isDirectory) {
        updaterLog.w { "Delta update skipped: staged files are missing (${stagingDir.absolutePath})" }
        return false
    }
    val newFiles = marker.readLines(Charsets.UTF_8).map(String::trim).filter(String::isNotEmpty)
    if (newFiles.none { it.equals(launcherExeName, ignoreCase = true) }) {
        updaterLog.w { "Delta update skipped: ${marker.name} does not list $launcherExeName (${newFiles.size} files)" }
        return false
    }
    marker.delete()
    launchSwap(
        target = target,
        sourceRoot = stagingDir,
        stagingDir = stagingDir,
        newFiles = newFiles,
        archiveToClean = null,
        onBeforeRestart = onBeforeRestart,
    )
    return true
}

internal const val installManifestName = "install-manifest.txt"

/**
 * Records every file of the new build in [installManifestName] (copied into the install folder with
 * the rest) and returns the files to delete: those the *previous* manifest listed, plus the
 * build-owned leftovers in `app\` and `runtime\` (see [buildOwnedLeftovers]), that the new build no
 * longer ships. Never a blind mirror, so anything the user keeps in the install folder survives.
 */
internal fun writeInstallManifest(sourceRoot: File, installRoot: File, newFiles: List<String>): List<String> {
    val newFiles = newFiles
        .filterNot { it.equals(installManifestName, ignoreCase = true) }
        .toSortedSet(String.CASE_INSENSITIVE_ORDER)
    File(sourceRoot, installManifestName).writeText(newFiles.joinToString("\r\n"), Charsets.UTF_8)
    val previous = File(installRoot, installManifestName).takeIf(File::isFile)
        ?.readLines(Charsets.UTF_8)
        .orEmpty()
    return (previous.map(String::trim) + buildOwnedLeftovers(installRoot))
        .filter { it.isNotEmpty() && it !in newFiles }
        // Relative paths inside the install folder only, and nothing the batch loop could misread.
        .filter { it.isBatchSafe() && !it.startsWith("\\") && ':' !in it && ".." !in it.split('\\') }
        .distinctBy { it.lowercase() }
}

/**
 * Files in places only the build ever writes: `app\*.jar`, `app\*.jsa` and everything under
 * `runtime\`. Whatever of these the new build does not ship goes, manifest or not. Jar names carry
 * a content hash, so every update unzipped by hand before the manifest existed left the previous
 * jars behind, and no manifest ever named them: one user's `app` folder had grown to 1.4 GB
 * (2026-10-17). The move to the native build would otherwise also keep the whole JVM runtime of an
 * install that never had a manifest.
 */
private fun buildOwnedLeftovers(installRoot: File): List<String> {
    fun relative(file: File) = file.relativeTo(installRoot).path.replace('/', '\\')
    val appArchives = File(installRoot, "app").listFiles { file ->
        file.isFile && (file.extension.equals("jar", ignoreCase = true) || file.extension.equals("jsa", ignoreCase = true))
    }.orEmpty().map(::relative)
    val runtimeFiles = File(installRoot, "runtime").takeIf(File::isDirectory)
        ?.walkTopDown()?.filter(File::isFile)?.map(::relative)?.toList()
        .orEmpty()
    return appArchives + runtimeFiles
}

/** The portable app-image root that holds Nuvio.exe, or null when this isn't a packaged run. */
private fun resolveInstallRoot(): File? {
    System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }?.let { appPath ->
        val exe = File(appPath)
        exe.parentFile?.let { if (exe.isFile) return it }
    }
    // Fallback: java.home is <installRoot>/runtime for a jpackage image.
    val javaHome = System.getProperty("java.home")?.takeIf { it.isNotBlank() } ?: return null
    val root = File(javaHome).parentFile ?: return null
    return root.takeIf { File(it, launcherExeName).isFile }
}

/** Always relaunch the canonical `Nuvio.exe` that the update replaced, never a renamed copy. */
internal fun resolveLauncherExe(installRoot: File): File = File(installRoot, launcherExeName)

/**
 * The extracted tree either is the app image (Nuvio.exe at its root) or wraps it in one folder,
 * depending on how the release zip was built. Return whichever directory holds the launcher.
 */
private fun locateAppImageRoot(stagingDir: File): File? {
    if (File(stagingDir, launcherExeName).isFile) return stagingDir
    stagingDir.listFiles(File::isDirectory)?.forEach { child ->
        if (File(child, launcherExeName).isFile) return child
    }
    return null
}

private fun extractZip(zip: File, targetDir: File) {
    val targetRoot = targetDir.canonicalFile.toPath()
    ZipFile(zip).use { archive ->
        val entries = archive.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val outFile = File(targetDir, entry.name).canonicalFile
            // Zip-slip guard: reject any entry that would resolve outside the staging directory.
            check(outFile.toPath().startsWith(targetRoot)) {
                "Refusing to extract entry outside the staging directory: ${entry.name}"
            }
            if (entry.isDirectory) {
                outFile.mkdirs()
            } else {
                outFile.parentFile?.mkdirs()
                archive.getInputStream(entry).use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
            }
        }
    }
}

internal fun writeHelperScript(
    workDir: File,
    pid: Long,
    childPids: List<Long> = emptyList(),
    sourceRoot: File,
    metaDir: File,
    installRoot: File,
    launcherExe: File,
    stagingDir: File,
    backupDir: File,
    stagedList: File,
    staleList: File,
    pidCheckFile: File,
    resultFile: File,
    logFile: File,
    archiveFile: File? = null,
    binaryFileCount: Int = 1,
    totalChangedFileCount: Int = binaryFileCount,
    parentWaitSeconds: Int = 45,
    exeLockWaitSeconds: Int = 30,
    relaunch: Boolean = true,
    selfDelete: Boolean = true,
): File {
    val lines = buildList {
        add("@echo off")
        add("title Nuvio Update")
        add("setlocal enableextensions")
        add("set \"PID=$pid\"")
        add("set \"SRC=${sourceRoot.absolutePath}\"")
        add("set \"META=${metaDir.absolutePath}\"")
        add("set \"DST=${installRoot.absolutePath}\"")
        add("set \"EXE=${launcherExe.absolutePath}\"")
        add("set \"STAGE=${stagingDir.absolutePath}\"")
        add("set \"BACKUP=${backupDir.absolutePath}\"")
        add("set \"STAGED_LIST=${stagedList.absolutePath}\"")
        add("set \"STALE=${staleList.absolutePath}\"")
        add("set \"PIDCHECK=${pidCheckFile.absolutePath}\"")
        add("set \"RESULT=${resultFile.absolutePath}\"")
        add("set \"LOG=${logFile.absolutePath}\"")
        add("set \"ARCHIVE=${archiveFile?.absolutePath.orEmpty()}\"")
        add("set \"BIN_FILES=$binaryFileCount\"")
        add("set \"CHANGED_FILES=$totalChangedFileCount\"")
        add("set \"TASKLIST=%SystemRoot%\\System32\\tasklist.exe\"")
        add("set \"FINDSTR=%SystemRoot%\\System32\\findstr.exe\"")
        add("set \"ROBOCOPY=%SystemRoot%\\System32\\robocopy.exe\"")
        add("set \"PING=%SystemRoot%\\System32\\ping.exe\"")
        add("set \"ATTRIB=%SystemRoot%\\System32\\attrib.exe\"")
        add("echo [%date% %time%] === update swap started (pid %PID%, bin=%BIN_FILES%, changed=%CHANGED_FILES%) ===>> \"%LOG%\"")

        // 1. Wait for parent Nuvio.exe (bounded; fail-safe if tasklist fails).
        add("set /a PTRIES=0")
        add(":waitloop")
        add("\"%TASKLIST%\" /fi \"PID eq %PID%\" /nh /fo csv 2>nul > \"%PIDCHECK%\"")
        add("if errorlevel 1 goto tasklist_failed")
        add("\"%FINDSTR%\" /c:\",\\\"%PID%\\\",\" \"%PIDCHECK%\" >nul 2>&1")
        add("if errorlevel 1 goto waitchildren")
        add("set /a PTRIES+=1")
        add("if %PTRIES% GEQ $parentWaitSeconds goto parent_timeout")
        add("\"%PING%\" -n 2 127.0.0.1 >nul")
        add("goto waitloop")

        add(":tasklist_failed")
        add("echo [%date% %time%] tasklist unavailable; waiting 3s before file-lock probe>> \"%LOG%\"")
        add("\"%PING%\" -n 4 127.0.0.1 >nul")
        add("goto waitchildren")

        add(":parent_timeout")
        add("echo [%date% %time%] FAILED: Nuvio (pid %PID%) did not exit within ${parentWaitSeconds}s>> \"%LOG%\"")
        add("set \"SKIP_RELAUNCH=1\"")
        add("call :write_result failed parent_timeout")
        add("goto abort_no_change")

        // 2. Wait briefly for child processes (TorrServer, nuvio-usenet, WebView2) to unlock files in DST.
        // Shared wait budget (20s total) prevents serial 15s*N stalls when multiple children linger.
        add(":waitchildren")
        add("set /a CHILD_WAITS=0")
        childPids.forEachIndexed { index, child ->
            add(":child$index")
            add("if %CHILD_WAITS% GEQ 20 goto waitchildren_done")
            add("\"%TASKLIST%\" /fi \"PID eq $child\" /nh /fo csv 2>nul > \"%PIDCHECK%\"")
            add("if errorlevel 1 goto child${index}_done")
            add("\"%FINDSTR%\" /c:\",\\\"$child\\\",\" \"%PIDCHECK%\" >nul 2>&1")
            add("if errorlevel 1 goto child${index}_done")
            add("set /a CHILD_WAITS+=1")
            add("\"%PING%\" -n 2 127.0.0.1 >nul")
            add("goto child$index")
            add(":child${index}_done")
        }
        add(":waitchildren_done")
        add("del /f /q \"%PIDCHECK%\" 2>nul")

        // 3. Pre-flight write-lock check on Nuvio.exe before modifying a single file in DST.
        add("if not exist \"%SRC%\\$launcherExeName\" goto after_lock_check")
        add("if not exist \"%DST%\\$launcherExeName\" goto after_lock_check")
        add("set /a LTRIES=0")
        add(":lockloop")
        add("\"%ATTRIB%\" -R -H -S \"%DST%\\$launcherExeName\" >nul 2>&1")
        add("2>nul (>>\"%DST%\\$launcherExeName\" call )")
        add("if not errorlevel 1 goto after_lock_check")
        add("set /a LTRIES+=1")
        add("if %LTRIES% GEQ $exeLockWaitSeconds goto exe_locked")
        add("\"%PING%\" -n 2 127.0.0.1 >nul")
        add("goto lockloop")
        add(":exe_locked")
        add("echo [%date% %time%] FAILED: $launcherExeName remained locked after ${exeLockWaitSeconds}s>> \"%LOG%\"")
        add("call :write_result failed exe_locked")
        add("goto abort_no_change")
        add(":after_lock_check")

        // 4. Back up every existing file in DST that Phase 1 or Phase 2 will overwrite so we can roll back cleanly.
        add("if exist \"%BACKUP%\" rmdir /s /q \"%BACKUP%\" 2>nul")
        add("mkdir \"%BACKUP%\" 2>nul")
        add("set \"BACKUP_ERR=0\"")
        add("set \"RB_RC=0\"")
        add("if exist \"%STAGED_LIST%\" for /f \"usebackq delims=\" %%F in (\"%STAGED_LIST%\") do call :backup_one \"%%F\"")
        add("call :backup_one \"$buildInfoRelativePath\"")
        add("call :backup_one \"$installManifestName\"")
        add("if \"%BACKUP_ERR%\"==\"1\" goto abort_no_change")

        // 5. Phase 1: copy binaries, DLLs and resources (never build-info.properties / install-manifest.txt).
        add("if \"%BIN_FILES%\"==\"0\" goto phase2_meta")
        add("echo [%date% %time%] copying %BIN_FILES% update file(s) into place>> \"%LOG%\"")
        add("\"%ROBOCOPY%\" \"%SRC%\" \"%DST%\" /E /IS /IT /R:15 /W:2 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        add("set \"RC=%ERRORLEVEL%\"")
        add("if %RC% GEQ 4 goto rollback_phase1")

        // 6. Phase 2: commit build-info.properties and install-manifest.txt only after Phase 1 succeeded.
        add(":phase2_meta")
        add("echo [%date% %time%] committing build metadata>> \"%LOG%\"")
        add("if exist \"%DST%\\$buildInfoRelativePath\" \"%ATTRIB%\" -R -H -S \"%DST%\\$buildInfoRelativePath\" >nul 2>&1")
        add("if exist \"%DST%\\$installManifestName\" \"%ATTRIB%\" -R -H -S \"%DST%\\$installManifestName\" >nul 2>&1")
        add("\"%ROBOCOPY%\" \"%META%\" \"%DST%\" /E /IS /IT /R:10 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        add("set \"RC=%ERRORLEVEL%\"")
        add("if %RC% GEQ 4 goto rollback_phase2")

        // 7. Remove stale files, record success, clean up backup/staging/archive, relaunch in DST.
        add("echo [%date% %time%] removing files the new build dropped>> \"%LOG%\"")
        add("if exist \"%STALE%\" for /f \"usebackq delims=\" %%F in (\"%STALE%\") do del /f /q \"%DST%\\%%F\" >>\"%LOG%\" 2>&1")
        add("del /f /q \"%STALE%\" 2>nul")
        add("del /f /q \"%STAGED_LIST%\" 2>nul")
        add("call :write_result ok swapped")
        add("if not \"%ARCHIVE%\"==\"\" if exist \"%ARCHIVE%\" del /f /q \"%ARCHIVE%\" 2>nul")
        add("rmdir /s /q \"%BACKUP%\" 2>nul")
        add("rmdir /s /q \"%META%\" 2>nul")
        add("rmdir /s /q \"%STAGE%\" 2>nul")
        if (relaunch) {
            add("echo [%date% %time%] relaunching Nuvio from %DST%>> \"%LOG%\"")
            add("start \"\" /D \"%DST%\" \"%EXE%\"")
        } else {
            add("echo [%date% %time%] swap completed (relaunch suppressed)>> \"%LOG%\"")
        }
        add("goto finish")

        add(":rollback_phase1")
        add("echo [%date% %time%] FAILED: robocopy phase 1 returned %RC%; rolling back>> \"%LOG%\"")
        add("call :do_rollback")
        add("call :write_result failed robocopy_phase1_%RC%")
        add("goto abort_after_rollback")

        add(":rollback_phase2")
        add("echo [%date% %time%] FAILED: robocopy phase 2 returned %RC%; rolling back>> \"%LOG%\"")
        add("call :do_rollback")
        add("call :write_result failed robocopy_phase2_%RC%")
        add("goto abort_after_rollback")

        add(":abort_after_rollback")
        add("if %RB_RC% LSS 4 rmdir /s /q \"%BACKUP%\" 2>nul")
        add(":abort_no_change")
        add("del /f /q \"%PIDCHECK%\" 2>nul")
        add("del /f /q \"%STALE%\" 2>nul")
        add("del /f /q \"%STAGED_LIST%\" 2>nul")
        add("rmdir /s /q \"%META%\" 2>nul")
        add("rmdir /s /q \"%STAGE%\" 2>nul")
        if (relaunch) {
            add("if not \"%ARCHIVE%\"==\"\" if exist \"%ARCHIVE%\" (")
            add("  echo [%date% %time%] revealing verified archive for manual extraction>> \"%LOG%\"")
            add("  start \"\" explorer.exe /select,\"%ARCHIVE%\"")
            add("  goto finish")
            add(")")
            add("if not \"%SKIP_RELAUNCH%\"==\"1\" if exist \"%EXE%\" (")
            add("  echo [%date% %time%] swap aborted; relaunching previous Nuvio from %DST%>> \"%LOG%\"")
            add("  start \"\" /D \"%DST%\" \"%EXE%\"")
            add(")")
        }
        add("goto finish")

        // Subroutines
        add(":backup_one")
        add("if \"%BACKUP_ERR%\"==\"1\" exit /b 0")
        add("set \"REL=%~1\"")
        add("if not exist \"%DST%\\%REL%\" exit /b 0")
        // Do not try to copy a directory as a file (robocopy Phase 1/2 will report the conflict and roll back).
        add("if exist \"%DST%\\%REL%\\\" exit /b 0")
        add("\"%ATTRIB%\" -R -H -S \"%DST%\\%REL%\" >nul 2>&1")
        add("for %%D in (\"%BACKUP%\\%REL%\") do if not exist \"%%~dpD\" mkdir \"%%~dpD\" 2>nul")
        add("copy /b /y \"%DST%\\%REL%\" \"%BACKUP%\\%REL%\" >nul 2>&1")
        add("if not errorlevel 1 exit /b 0")
        add("echo [%date% %time%] FAILED: could not back up %REL%>> \"%LOG%\"")
        add("call :write_result failed backup_failed")
        add("set \"BACKUP_ERR=1\"")
        add("exit /b 1")

        add(":do_rollback")
        add("if exist \"%STAGED_LIST%\" for /f \"usebackq delims=\" %%F in (\"%STAGED_LIST%\") do call :remove_added \"%%F\"")
        add("call :remove_added \"$buildInfoRelativePath\"")
        add("call :remove_added \"$installManifestName\"")
        add("set \"RB_RC=0\"")
        add("if exist \"%BACKUP%\" (")
        add("  \"%ROBOCOPY%\" \"%BACKUP%\" \"%DST%\" /E /IS /IT /R:10 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        add("  set \"RB_RC=%ERRORLEVEL%\"")
        add(")")
        add("if %RB_RC% GEQ 4 echo [%date% %time%] WARNING: rollback robocopy returned %RB_RC%; preserving backup at %BACKUP%>> \"%LOG%\"")
        add("exit /b 0")

        add(":remove_added")
        add("set \"REL=%~1\"")
        add("if exist \"%DST%\\%REL%\\\" exit /b 0")
        add("if not exist \"%BACKUP%\\%REL%\" if exist \"%DST%\\%REL%\" del /f /q \"%DST%\\%REL%\" >nul 2>&1")
        add("exit /b 0")

        add(":write_result")
        add("> \"%RESULT%\" (")
        add("  echo status=%~1")
        add("  echo reason=%~2")
        add("  echo changed_files=%CHANGED_FILES%")
        add(")")
        add("exit /b 0")

        add(":finish")
        if (selfDelete) {
            add("(goto) 2>nul & del \"%~f0\"")
        }
        add("")
    }
    val batFile = File(workDir, "apply-update.bat")
    batFile.writeText(lines.joinToString("\r\n"), Charsets.US_ASCII)
    return batFile
}

private fun swapResultCandidates(): List<File> = buildList {
    add(File(portableUpdatesDirectory(), swapResultFileName))
    resolveInstallRoot()?.let { add(File(File(it, fallbackUpdateDirName), swapResultFileName)) }
}.distinctBy { it.absolutePath.lowercase(Locale.ROOT) }

private fun consumeSwapResultOutcome(): PendingSwapOutcome {
    val existing = swapResultCandidates().filter(File::isFile)
    if (existing.isEmpty()) return PendingSwapOutcome.Unknown
    val resultFile = existing.maxByOrNull { it.lastModified() } ?: return PendingSwapOutcome.Unknown
    val props = runCatching {
        Properties().apply { resultFile.inputStream().use { load(it) } }
    }.getOrNull()
    existing.forEach { runCatching { it.delete() } }
    if (props == null) return PendingSwapOutcome.Unknown
    val status = props.getProperty("status")?.trim()?.lowercase(Locale.ROOT)
    val reason = props.getProperty("reason")?.trim().orEmpty()
    val changedFiles = props.getProperty("changed_files")?.trim()?.toIntOrNull()
    return when (status) {
        "failed" -> {
            updaterLog.w { "Previous in-place update swap failed ($reason); dropping optimistic marker" }
            PendingSwapOutcome.Failed
        }
        "ok" -> {
            updaterLog.i { "Previous in-place update swap succeeded (changed_files=${changedFiles ?: -1})" }
            if (changedFiles == 0) PendingSwapOutcome.SucceededUnchanged else PendingSwapOutcome.Succeeded
        }
        else -> PendingSwapOutcome.Unknown
    }
}

private fun revealInExplorer(archive: File) {
    ProcessBuilder(explorerSelectCommand(archive)).start()
}

/**
 * Give the Result a moment to propagate / the UI a frame to react, then exit through the hardened
 * restart path (marking single-instance as exiting, bounded EDT shutdown, hard-ceiling halt guard).
 */
private fun scheduleExit() {
    com.nuvio.app.exitSoon(delayMs = 1_200L, threadName = "nuvio-update-exit")
}

private fun isWritable(dir: File): Boolean = runCatching {
    val probe = File(dir, ".nuvio-update-probe-${System.nanoTime()}")
    probe.outputStream().use { it.write(0) }
    probe.delete()
    true
}.getOrDefault(false)

private fun deleteRecursively(dir: File) {
    if (!dir.exists()) return
    dir.walkBottomUp().forEach { runCatching { it.delete() } }
}

/**
 * Printable ASCII without cmd.exe metacharacters that break quoting, `for /f`, or `cmd /c`
 * command splitting (`%`, `!`, `"`, `&`, `^`, `(`, `)`, `<`, `>`, `|`, `;`, `,`, `=`).
 */
internal fun String.isBatchSafe(): Boolean =
    isNotEmpty() && all { ch ->
        ch.code in 32..126 &&
            ch != '%' && ch != '!' && ch != '"' &&
            ch != '&' && ch != '^' && ch != '(' && ch != ')' &&
            ch != '<' && ch != '>' && ch != '|' &&
            ch != ';' && ch != ',' && ch != '='
    }

private fun portableUpdatesDirectory(): File {
    return DesktopStorage.rootDir.resolve("updates").toFile()
}

private fun ByteArray.toHexString(): String {
    val hexChars = "0123456789abcdef"
    val result = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        result.append(hexChars[value shr 4])
        result.append(hexChars[value and 0x0F])
    }
    return result.toString()
}

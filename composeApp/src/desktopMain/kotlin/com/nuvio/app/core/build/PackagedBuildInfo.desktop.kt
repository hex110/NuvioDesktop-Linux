package com.nuvio.app.core.build

import java.io.File
import java.util.Properties

/**
 * Reads the build stamp the packaging task wrote beside the application jars.
 *
 * The file sits in the app image's `app/` directory, which is also where this class's own jar
 * lives, so the running build is located from its own code source rather than from a guess about
 * the install layout. An in-place update replaces that directory wholesale, so the stamp always
 * describes the code that is actually executing — including a build the user dropped in by hand,
 * which is the case the version name alone could never show.
 */
internal object PackagedBuildInfo {
    internal data class ReadResult(
        val build: PackagedBuild?,
        val mismatchReason: String? = null,
    )

    private val readResult: ReadResult by lazy { read() }

    val current: PackagedBuild? get() = readResult.build

    /**
     * True when `app/build-info.properties` exists on disk but disagrees with the running
     * executable (version name/code or native exe size), indicating a partial or mismatched swap.
     */
    val stampMismatch: Boolean get() = readResult.mismatchReason != null

    val stampMismatchReason: String? get() = readResult.mismatchReason

    /**
     * A `gradlew run` launch: the code is loaded from the build's own output - its classes
     * directory or the module jar in build/libs - rather than from an app image. An installed or
     * packaged image (even one unpacked inside build/compose) loads from its own app/ folder, and a
     * native image has no code source at all, so neither is mistaken for one.
     */
    val isDevelopmentRun: Boolean by lazy {
        val source = runCatching {
            PackagedBuildInfo::class.java.protectionDomain?.codeSource?.location?.toURI()?.let(::File)
        }.getOrNull() ?: return@lazy false
        source.isDirectory || source.parentFile?.let { it.name == "libs" && it.parentFile?.name == "build" } == true
    }

    private fun read(): ReadResult {
        val file = locate() ?: return ReadResult(build = null)
        val props = runCatching {
            Properties().apply { file.inputStream().use { load(it) } }
        }.getOrNull() ?: return ReadResult(build = null)
        val runningNativeExeSize = if (NativeImageSupport.inImage) {
            System.getProperty("jpackage.app-path")
                ?.takeIf(String::isNotBlank)
                ?.let(::File)
                ?.takeIf(File::isFile)
                ?.length()
        } else {
            null
        }
        val result = parseBuildInfo(
            props = props,
            runningVersionName = AppVersionConfig.DESKTOP_VERSION_NAME,
            runningVersionCode = AppVersionConfig.DESKTOP_VERSION_CODE,
            runningNativeExeSize = runningNativeExeSize,
        )
        result.mismatchReason?.let { reason ->
            System.err.println(
                "Warn: (PackagedBuildInfo) ignoring ${file.absolutePath}: $reason " +
                    "(possible partial update; refusing to label old binary as new build)",
            )
        }
        return result
    }

    /**
     * Parses [props] and verifies that its stamped version and (on native builds) executable size
     * agree with the running binary. Visible for tests.
     */
    internal fun parseBuildInfo(
        props: Properties,
        runningVersionName: String,
        runningVersionCode: Int,
        runningNativeExeSize: Long? = null,
    ): ReadResult {
        val id = props.getProperty("BUILD_ID")?.trim()?.takeIf { it.isNotBlank() }
            ?: return ReadResult(build = null)
        val stampedVersion = props.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotBlank() }
        if (stampedVersion != null && stampedVersion != runningVersionName) {
            return ReadResult(
                build = null,
                mismatchReason = "VERSION_NAME=$stampedVersion does not match running binary ($runningVersionName)",
            )
        }
        val stampedCode = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull()
        if (stampedCode != null && stampedCode != runningVersionCode) {
            return ReadResult(
                build = null,
                mismatchReason = "VERSION_CODE=$stampedCode does not match running binary ($runningVersionCode)",
            )
        }
        val stampedExeSize = props.getProperty("EXE_SIZE")?.trim()?.toLongOrNull()
        if (runningNativeExeSize != null && stampedExeSize != null && stampedExeSize != runningNativeExeSize) {
            return ReadResult(
                build = null,
                mismatchReason = "EXE_SIZE=$stampedExeSize does not match running Nuvio.exe ($runningNativeExeSize bytes)",
            )
        }
        return ReadResult(
            build = PackagedBuild(
                id = id,
                buildTime = props.getProperty("BUILD_TIME")?.trim()?.takeIf { it.isNotBlank() },
                gitCommit = props.getProperty("GIT_COMMIT")?.trim()?.takeIf { it.isNotBlank() },
                channel = props.getProperty("CHANNEL")?.trim()?.takeIf { it.isNotBlank() },
            ),
        )
    }

    private fun locate(): File? {
        val codeSource = runCatching {
            PackagedBuildInfo::class.java.protectionDomain?.codeSource?.location?.toURI()?.let(::File)
        }.getOrNull()
        // A packaged run resolves to <install>/app/<jar>; a `gradlew run` launch resolves to a
        // classes directory, where no stamp exists and callers fall back to the version alone.
        codeSource?.let { if (it.isFile) it.parentFile else it }
            ?.resolve("build-info.properties")?.takeIf(File::isFile)
            ?.let { return it }
        // A native image has no code source; it lays the install out like jpackage and sets
        // jpackage.app-path (NativeImageSupport), so the stamp is at <install>/app/.
        return System.getProperty("jpackage.app-path")?.takeIf(String::isNotBlank)
            ?.let { File(it).parentFile?.resolve("app")?.resolve("build-info.properties") }
            ?.takeIf(File::isFile)
    }
}

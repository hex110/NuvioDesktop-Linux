package com.nuvio.app.features.usenet

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

import com.nuvio.app.features.streams.StreamItem

/**
 * Usenet releases that failed to open because of the release itself (missing articles, a password,
 * an archive the engine cannot read): failover, autoplay, next-episode autoplay, the library
 * downloader and "reuse last link" skip them instead of asking the engine again. A provider or
 * engine failure is not the release's fault and is not recorded. A release that opens is forgotten.
 *
 * A release is its NZB link and file pick: a season pack picked by episode is one release, so a pack
 * that failed on S01E01 is skipped for S01E02 too. Another upload of it (a re-up, or one of
 * [StreamItem.usenetAlternates]) is a different link and is judged on its own.
 *
 * Failures that stay true ([LASTING]: articles gone or broken, or nothing but zeros) are also kept
 * on disk for [KEEP_MS], beside the NZB cache, as a SHA-256 of the key (never the link, which can
 * hold an indexer key), with the providers they failed on: adding or swapping a provider gives the
 * release another try. The rest (a password, a hole limit that depends on settings) last this run.
 */
internal object UsenetFailedReleases {
    private const val MAX = 200
    private const val FILE = "usenet-failed-releases.json"
    private const val MAX_KEPT = 5_000
    private const val KEEP_MS = 30L * 24 * 60 * 60 * 1000

    /** Failures that are the upload's for good: no other attempt on the same providers would differ. */
    internal val LASTING = setOf("missing-article", "invalid-article", "blank-content")

    /** This run's failures: why, and on which providers (a changed provider set gives the release another try). */
    private data class RunFailure(val reason: String, val providers: String)

    private val failed = LinkedHashMap<String, RunFailure>()
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(KeptFailure.serializer())
    private var kept: LinkedHashMap<String, KeptFailure>? = null
    /** Each change to [kept] gets the next number; the file is only ever written forward (see [persist]). */
    private var keptSeq = 0L
    private var writtenSeq = 0L
    private val fileLock = Any()
    private val changes = MutableStateFlow(0)

    /** Moves on whenever a release is recorded or forgotten, so the source lists can mark it again. */
    val version: StateFlow<Int> = changes.asStateFlow()

    @Serializable
    internal data class KeptFailure(val id: String, val kind: String, val at: Long, val providers: String)

    /** The folder the record lives in; tests point it elsewhere. */
    internal var directory: () -> File = { usenetNzbCacheDir().parentFile ?: usenetNzbCacheDir() }

    /** The providers a release is fetched from: an addon's own servers, or the enabled providers. */
    internal var providerHosts: (StreamItem) -> List<String> = { stream ->
        stream.usenetServers?.takeIf { it.isNotEmpty() }?.map { server ->
            runCatching { java.net.URI(server).host }.getOrNull() ?: server
        } ?: UsenetSettingsRepository.sources.providers.filter { it.enabled }.map { it.host }
    }

    internal var now: () -> Long = { System.currentTimeMillis() }

    fun key(stream: StreamItem): String? {
        val nzb = stream.nzbUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return "$nzb|${stream.fileIdx ?: ""}|${stream.fileMustInclude.orEmpty()}"
    }

    fun record(stream: StreamItem, reason: String) {
        val key = key(stream) ?: return
        val providers = providersOf(stream)
        val pending = synchronized(failed) {
            failed.remove(key)
            failed[key] = RunFailure(reason, providers)
            while (failed.size > MAX) failed.remove(failed.keys.first())
            if (reason in LASTING) {
                val store = load()
                val id = sha256(key)
                store.remove(id)
                store[id] = KeptFailure(id, reason, now(), providers)
                while (store.size > MAX_KEPT) store.remove(store.keys.first())
                snapshotForSave(store)
            } else {
                null
            }
        }
        pending?.let(::persist)
        changes.update { it + 1 }
    }

    fun forget(stream: StreamItem) {
        val key = key(stream) ?: return
        var pending: PendingSave? = null
        val changed = synchronized(failed) {
            val wasFailed = failed.remove(key) != null
            val store = load()
            val wasKept = store.remove(sha256(key)) != null
            if (wasKept) pending = snapshotForSave(store)
            wasFailed || wasKept
        }
        pending?.let(::persist)
        if (changed) changes.update { it + 1 }
    }

    /** Why this upload (not its alternates) failed, or null when it has not, or not on these providers. */
    internal fun failure(stream: StreamItem): String? {
        val key = key(stream) ?: return null
        val providers = providersOf(stream)
        return synchronized(failed) {
            failed[key]?.takeIf { it.providers == providers }?.reason
                ?: load()[sha256(key)]?.takeIf { now() - it.at < KEEP_MS && it.providers == providers }?.kind
        }
    }

    /**
     * True when [stream] is not worth opening: it failed, and so did every other upload of it it
     * carries, unless it failed as a release (a password, a compressed archive), which every
     * upload shares.
     */
    fun hasFailed(stream: StreamItem): Boolean {
        val reason = failure(stream) ?: return false
        if (stream.usenetAlternates.isEmpty() || !usenetIncompleteFailure(reason)) return true
        val others = uploads(stream).drop(1).map { failure(it) }
        // Another upload that failed as the release (a password, a compressed archive) speaks for all of them,
        // including the ones not tried after it.
        return others.all { it != null } || others.any { it != null && !usenetIncompleteFailure(it) }
    }

    /** [stream] and the other uploads of it it carries, each as a stream of its own. */
    internal fun uploads(stream: StreamItem): List<StreamItem> =
        listOf(stream) + stream.usenetAlternates.map { stream.copy(nzbUrl = it, usenetAlternates = emptyList()) }

    /** Forgets this run's failures and the kept ones (tests, and the record's own reset). */
    internal fun clear() {
        synchronized(failed) {
            failed.clear()
            kept = LinkedHashMap()
            keptSeq++
            synchronized(fileLock) {
                writtenSeq = keptSeq
                runCatching { File(directory(), FILE).delete() }
            }
        }
        changes.update { it + 1 }
    }

    /** Drops what is held in memory, so the kept record is read again (tests: a restart). */
    internal fun forgetRun(): Unit = synchronized(failed) {
        failed.clear()
        kept = null
    }

    private fun providersOf(stream: StreamItem): String =
        sha256(providerHosts(stream).map { it.trim().lowercase() }.sorted().joinToString(",")).take(16)

    private fun load(): LinkedHashMap<String, KeptFailure> = kept ?: runCatching {
        val file = File(directory(), FILE)
        val cutoff = now() - KEEP_MS
        if (!file.isFile) LinkedHashMap() else json.decodeFromString(serializer, file.readText())
            .filter { it.at > cutoff }
            .associateByTo(LinkedHashMap()) { it.id }
    }.getOrElse { LinkedHashMap() }.also { kept = it }

    private class PendingSave(val seq: Long, val entries: List<KeptFailure>)

    /** Under the [failed] lock: what to write, numbered. The writing itself happens outside it ([persist]). */
    private fun snapshotForSave(store: LinkedHashMap<String, KeptFailure>): PendingSave =
        PendingSave(++keptSeq, store.values.toList())

    /**
     * Writes [pending] unless a later state was written already. Off the [failed] lock, so the source lists'
     * reads on the UI thread never wait on the disk.
     */
    private fun persist(pending: PendingSave) = synchronized(fileLock) {
        if (pending.seq <= writtenSeq) return@synchronized
        writtenSeq = pending.seq
        runCatching {
            val dir = directory().apply { mkdirs() }
            File(dir, FILE).writeText(json.encodeToString(serializer, pending.entries))
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * True when [error] means no Usenet release can open right now (the engine is missing or did not
 * start, or the providers refused): failover then moves past every Usenet row at once instead of
 * waiting on the engine for each of them.
 */
/** The upload is missing or damaged data, which another upload of the same release may not be. */
internal fun usenetIncompleteUpload(error: Throwable): Boolean =
    usenetIncompleteFailure((error as? UsenetPreparationException)?.failure)

/** An engine failure that means the upload lacks articles (or holds broken ones). */
internal fun usenetIncompleteFailure(failure: String?): Boolean =
    failure in setOf("missing-article", "hole-limit", "invalid-article", "blank-content")

/** The engine skipped a compressed 7z over the size limit (Settings > Usenet). */
internal fun usenetCompressedSkip(error: Throwable): Boolean =
    (error as? UsenetPreparationException)?.failure == "archive-compressed"

internal fun usenetUnavailable(error: Throwable): Boolean {
    val preparation = error as? UsenetPreparationException ?: return false
    return preparation.scope != UsenetPreparationException.Scope.SOURCE
}

/**
 * The engine's verdict on a playing session (its diagnostics' "streamFailure"): set once the
 * release turned out unplayable mid-stream, such as "missing-article" or "invalid-article". The
 * player only sees that as the file ending early, so it asks instead. Null while all is well.
 */
internal fun usenetStreamFailure(diagnostics: JsonObject?): String? =
    runCatching { diagnostics?.get("streamFailure")?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }

/**
 * The engine's own error behind [usenetStreamFailure] ("invalid Usenet article or layout: article CRC
 * mismatch"), for the log only. A damaged article has already been fetched a second time by then,
 * from another provider when there is one; this says what the second answer was. Null if absent.
 */
internal fun usenetStreamFailureDetail(diagnostics: JsonObject?): String? =
    runCatching { diagnostics?.get("streamFailureDetail")?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }

/** A compressed 7z decoding its way to a read: how far it got and the offset it is heading for. */
internal data class UsenetDecodeProgress(val decodedBytes: Long, val targetBytes: Long, val sizeBytes: Long)

/** Null unless a read is waiting for the compressed-7z decoder to reach it. */
internal fun usenetDecodeProgress(diagnostics: JsonObject?): UsenetDecodeProgress? = runCatching {
    if (!usenetCompressed7z(diagnostics)) return@runCatching null
    fun long(name: String) = diagnostics?.get(name)?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
    val target = long("compressed7zWaitingFor")
    val decoded = long("compressed7zDecodedBytes")
    if (target <= decoded) null else UsenetDecodeProgress(decoded, target, long("compressed7zSize"))
}.getOrNull()

/** "830 MB / 3.9 GB": how far the decoder is towards the read it is serving. */
internal fun usenetDecodeProgressLabel(progress: UsenetDecodeProgress): String {
    fun size(bytes: Long): String = if (bytes >= 1_000_000_000L) {
        val tenths = (bytes + 50_000_000L) / 100_000_000L
        "${tenths / 10}.${tenths % 10} GB"
    } else {
        "${(bytes + 500_000L) / 1_000_000L} MB"
    }
    return "${size(progress.decodedBytes)} / ${size(progress.targetBytes)}"
}

/** Whether the session plays a compressed 7z through the engine's decoder. */
internal fun usenetCompressed7z(diagnostics: JsonObject?): Boolean =
    runCatching { diagnostics?.get("compressed7z")?.jsonPrimitive?.booleanOrNull }.getOrNull() == true

/**
 * Splits SABnzbd's "Release.Name{{password}}" convention: the name without the password, and the
 * password (null when the name carries none). The engine is given it when the NZB has none.
 */
internal fun usenetNamePassword(name: String): Pair<String, String?> {
    val match = NAME_PASSWORD.find(name) ?: return name to null
    val password = match.groupValues[1].trim().takeIf { it.isNotEmpty() && it.length <= 1024 }
    return name.removeRange(match.range).trim() to password
}

private val NAME_PASSWORD = Regex("""\{\{(.+?)\}\}""")

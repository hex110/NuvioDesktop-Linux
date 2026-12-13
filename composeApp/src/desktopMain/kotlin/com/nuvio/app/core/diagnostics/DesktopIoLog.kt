package com.nuvio.app.core.diagnostics

import co.touchlab.kermit.Logger
import com.nuvio.app.core.perf.PerfTelemetry
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import kotlin.concurrent.thread

/**
 * One `(IoMinute)` line a minute: what the PC's network adapters, Nuvio itself and each of its child
 * processes (WebView2, the Usenet engine) moved in that minute, with whether Nuvio was in front.
 *
 * `(PerfNet)` only sees the app's own HTTP clients; mpv (trailers, the player), libtorrent, WebView2
 * and the Usenet engine go around it. A Dec 2026 report of ~135 MB an hour with Nuvio idle in the
 * background, still there after the Home trailers learned to hold, needs those counted too. Windows
 * has no per-process network counter short of admin-only TCP statistics, so this logs the process
 * I/O counters (socket traffic lands mostly in "other") beside the whole PC's adapter totals: a
 * steady "other" on Nuvio or a child while the PC's adapters move the same names the culprit.
 */
internal object DesktopIoLog {
    private const val IntervalMillis = 60_000L
    private val log = Logger.withTag("IoMinute")

    @Volatile
    private var started = false

    /** False while the window is minimised or hidden to the tray (DesktopIdleHeapTrim feeds it). */
    @Volatile
    var windowShown: Boolean = true

    fun start() {
        if (started) return
        started = true
        thread(isDaemon = true, name = "nuvio-io-log", priority = Thread.MIN_PRIORITY) {
            var previous: IoSnapshot? = null
            while (true) {
                val now = try {
                    snapshot()
                } catch (_: UnsatisfiedLinkError) {
                    log.w { "player bridge has no I/O counters; no (IoMinute) lines this run" }
                    return@thread
                } catch (error: Throwable) {
                    log.w { "I/O sample failed: ${error.message}" }
                    null
                }
                if (now != null) {
                    previous?.let { before ->
                        val front = runCatching { NativePlayerBridge.isForegroundProcess() }.getOrDefault(true)
                        log.i {
                            describeIoMinute(
                                before = before,
                                after = now,
                                screen = PerfTelemetry.visibleScreen,
                                inFront = front,
                                shown = windowShown,
                            )
                        }
                    }
                    previous = now
                }
                try {
                    Thread.sleep(IntervalMillis)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
    }

    private fun snapshot(): IoSnapshot {
        val counters = LongArray(3)
        val self = if (NativePlayerBridge.processIoBytes(0L, counters)) IoCounters.of(counters) else null
        val adapters = LongArray(2)
        val network = if (NativePlayerBridge.networkAdapterBytes(adapters)) adapters[0] to adapters[1] else null
        val children = runCatching {
            ProcessHandle.current().descendants().toList().mapNotNull { child ->
                val pid = child.pid()
                val values = LongArray(3)
                if (!NativePlayerBridge.processIoBytes(pid, values)) return@mapNotNull null
                val name = child.info().command().map { java.io.File(it).name }.orElse("pid $pid")
                pid to ChildIo(name, IoCounters.of(values))
            }.toMap()
        }.getOrDefault(emptyMap())
        return IoSnapshot(
            atMillis = System.currentTimeMillis(),
            network = network,
            self = self,
            children = children,
        )
    }
}

internal data class IoCounters(val read: Long, val write: Long, val other: Long) {
    operator fun minus(earlier: IoCounters) = IoCounters(
        read = (read - earlier.read).coerceAtLeast(0L),
        write = (write - earlier.write).coerceAtLeast(0L),
        other = (other - earlier.other).coerceAtLeast(0L),
    )

    operator fun plus(more: IoCounters) = IoCounters(read + more.read, write + more.write, other + more.other)

    val total: Long get() = read + write + other

    companion object {
        val Zero = IoCounters(0L, 0L, 0L)
        fun of(values: LongArray) = IoCounters(values[0], values[1], values[2])
    }
}

internal data class ChildIo(val name: String, val counters: IoCounters)

internal data class IoSnapshot(
    val atMillis: Long,
    /** The PC's adapter bytes since boot, in to out; null when Windows would not say. */
    val network: Pair<Long, Long>?,
    val self: IoCounters?,
    val children: Map<Long, ChildIo>,
)

/**
 * The `(IoMinute)` line for the stretch between [before] and [after]. A child that started in the
 * stretch counts from zero; children are grouped by executable, and ones that moved nothing are left out.
 */
internal fun describeIoMinute(
    before: IoSnapshot,
    after: IoSnapshot,
    screen: String,
    inFront: Boolean,
    shown: Boolean,
): String = buildString {
    val seconds = ((after.atMillis - before.atMillis) / 1000L).coerceAtLeast(0L)
    append("${seconds}s screen=$screen front=${if (inFront) "yes" else "no"} shown=${if (shown) "yes" else "no"}")
    append(" | PC net ")
    val beforeNet = before.network
    val afterNet = after.network
    if (beforeNet != null && afterNet != null) {
        append("in=${ioBytes(afterNet.first - beforeNet.first)} out=${ioBytes(afterNet.second - beforeNet.second)}")
    } else {
        append("n/a")
    }
    append(" | Nuvio ")
    val beforeSelf = before.self
    val afterSelf = after.self
    append(if (beforeSelf != null && afterSelf != null) ioTriple(afterSelf - beforeSelf) else "n/a")
    val grouped = sortedMapOf<String, Pair<Int, IoCounters>>()
    for ((pid, child) in after.children) {
        val delta = child.counters - (before.children[pid]?.counters ?: IoCounters.Zero)
        val (count, sum) = grouped[child.name] ?: (0 to IoCounters.Zero)
        grouped[child.name] = (count + 1) to (sum + delta)
    }
    grouped.entries
        .filter { it.value.second.total > 0L }
        .sortedByDescending { it.value.second.total }
        .forEach { (name, value) ->
            val (count, sum) = value
            append(" | $name")
            if (count > 1) append(" x$count")
            append(" ").append(ioTriple(sum))
        }
}

private fun ioTriple(counters: IoCounters): String =
    "read=${ioBytes(counters.read)} write=${ioBytes(counters.write)} other=${ioBytes(counters.other)}"

internal fun ioBytes(bytes: Long): String {
    val value = bytes.coerceAtLeast(0L)
    return when {
        value >= 1024L * 1024L -> "%.1fMB".format(java.util.Locale.ROOT, value / (1024.0 * 1024.0))
        value >= 1024L -> "${value / 1024L}KB"
        else -> "${value}B"
    }
}

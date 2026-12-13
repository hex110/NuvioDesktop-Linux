package com.nuvio.app.core.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopIoLogTest {
    @Test
    fun minuteLineGroupsChildrenAndCountsNewOnesFromZero() {
        val before = IoSnapshot(
            atMillis = 0L,
            network = 1_000L to 500L,
            self = IoCounters(100L, 100L, 100L),
            children = mapOf(
                10L to ChildIo("msedgewebview2.exe", IoCounters(0L, 0L, 1_000L)),
                11L to ChildIo("msedgewebview2.exe", IoCounters(0L, 0L, 0L)),
                12L to ChildIo("idle.exe", IoCounters(5L, 5L, 5L)),
            ),
        )
        val after = IoSnapshot(
            atMillis = 60_000L,
            network = (1_000L + 3L * 1024 * 1024) to (500L + 2_048L),
            self = IoCounters(100L, 1_124L, 100L + 2L * 1024 * 1024),
            children = mapOf(
                10L to ChildIo("msedgewebview2.exe", IoCounters(0L, 0L, 1_000L + 1_024L)),
                11L to ChildIo("msedgewebview2.exe", IoCounters(0L, 0L, 1_024L)),
                12L to ChildIo("idle.exe", IoCounters(5L, 5L, 5L)),
                13L to ChildIo("nuvio-usenet.exe", IoCounters(0L, 0L, 4_096L)),
            ),
        )

        assertEquals(
            "60s screen=Home front=no shown=yes | PC net in=3.0MB out=2KB" +
                " | Nuvio read=0B write=1KB other=2.0MB" +
                " | nuvio-usenet.exe read=0B write=0B other=4KB" +
                " | msedgewebview2.exe x2 read=0B write=0B other=2KB",
            describeIoMinute(before, after, screen = "Home", inFront = false, shown = true),
        )
    }

    @Test
    fun missingCountersSayNotAvailable() {
        val empty = IoSnapshot(0L, null, null, emptyMap())
        assertEquals(
            "0s screen=Home front=yes shown=no | PC net n/a | Nuvio n/a",
            describeIoMinute(empty, empty, screen = "Home", inFront = true, shown = false),
        )
    }
}

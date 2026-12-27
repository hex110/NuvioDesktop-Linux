package com.nuvio.app

import com.nuvio.app.core.storage.DesktopStorage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

/**
 * Starts a fresh Nuvio once this process has exited, so the new copy wins the single-instance
 * claim and starts from what this one staged (a settings import, another account's folder), then
 * exits this one. False on a dev run, which has no launcher to start; nothing is exited then.
 */
internal fun relaunchAfterExit(scriptName: String): Boolean {
    val launcher = System.getProperty("jpackage.app-path")
        ?.takeIf { it.isNotBlank() }
        ?.let(Path::of)
        ?.takeIf(Files::isRegularFile)
        ?: return false
    val pid = ProcessHandle.current().pid()
    // Children too (TorrServer, WebView2): a portable switch copies the data folder at the next
    // startup, and TorrServer holds a lock on its database until it has really gone. Captured
    // before the helper below is started, so the helper never waits on itself.
    val childPids = ProcessHandle.current().descendants().map { it.pid() }.toList()
    val installDir = launcher.parent
    // Neither the script nor anyone's working directory may sit in the data folder: Windows won't
    // rename a folder that is some process's current directory or holds an open file, and a
    // portable switch renames it (`data` -> `data.old`) at the very next startup.
    val script = Path.of(System.getProperty("java.io.tmpdir")).resolve("nuvio-$pid-$scriptName")
    val lines = buildList {
        add("@echo off")
        add("setlocal enableextensions")
        add("chcp 65001 >nul 2>&1")
        add("set \"PID=$pid\"")
        add("set \"EXE=$launcher\"")
        add("set \"TASKLIST=%SystemRoot%\\System32\\tasklist.exe\"")
        add("set \"FINDSTR=%SystemRoot%\\System32\\findstr.exe\"")
        add("set \"PING=%SystemRoot%\\System32\\ping.exe\"")
        add("set /a PTRIES=0")
        add(":waitloop")
        add("\"%TASKLIST%\" /fi \"PID eq %PID%\" /nh /fo csv 2>nul | \"%FINDSTR%\" /c:\",\\\"%PID%\\\",\" >nul")
        add("if not errorlevel 1 if %PTRIES% lss 45 (")
        add("  set /a PTRIES+=1")
        add("  \"%PING%\" -n 2 127.0.0.1 >nul")
        add("  goto waitloop")
        add(")")
        // Children share a bounded wait budget (20s total): orphans that refuse to die must not
        // delay or block the restart.
        add("set /a CHILD_WAITS=0")
        childPids.forEachIndexed { index, child ->
            add(":child$index")
            add("if %CHILD_WAITS% GEQ 20 goto children_done")
            add("\"%TASKLIST%\" /fi \"PID eq $child\" /nh /fo csv 2>nul | \"%FINDSTR%\" /c:\",\\\"$child\\\",\" >nul")
            add("if not errorlevel 1 (")
            add("  set /a CHILD_WAITS+=1")
            add("  \"%PING%\" -n 2 127.0.0.1 >nul")
            add("  goto child$index")
            add(")")
        }
        add(":children_done")
        add("start \"\" /D \"$installDir\" \"%EXE%\"")
        add("(goto) 2>nul & del \"%~f0\"")
        add("")
    }
    Files.writeString(script, lines.joinToString("\r\n"), Charsets.UTF_8)
    // /d disables Command Processor AutoRun; leading `call` prevents cmd /c from stripping outer
    // quotes when %TEMP% contains metacharacters; discarding stdio prevents inherited pipe stalls.
    ProcessBuilder(
        "cmd.exe", "/d", "/c", "start", "Nuvio Restart", "/min",
        "cmd.exe", "/d", "/c", "call \"${script}\"",
    )
        .directory(installDir.toFile())
        .redirectInput(ProcessBuilder.Redirect.PIPE)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    exitSoon()
    return true
}

private val exitSoonStarted = AtomicBoolean(false)

/**
 * Closes Nuvio through the window's normal exit (so stores flush and the player shuts down),
 * forcing it if that has not finished within a bounded window — even if the EDT or a shutdown
 * hook hangs.
 */
internal fun exitSoon(delayMs: Long = 800L, threadName: String = "nuvio-restart-exit") {
    DesktopSingleInstance.markExiting()
    if (!exitSoonStarted.compareAndSet(false, true)) return
    Thread {
        runCatching { Thread.sleep(delayMs) }
        // Hard-ceiling guard started before touching the EDT, so a deadlocked EDT or stuck
        // shutdown hook can never leave Nuvio sitting as a zombie process holding instance.lock.
        Thread({
            runCatching { Thread.sleep(12_000L) }
            runCatching { DesktopStorage.flushAll() }
            runCatching { com.nuvio.app.features.player.desktop.DisplayRefreshSwitcher.restoreNow() }
            runCatching { com.nuvio.app.features.music.potoken.BotGuardBrowser.stopAllAtExit() }
            Runtime.getRuntime().halt(0)
        }, "$threadName-hard-guard").apply { isDaemon = true }.start()

        val done = CountDownLatch(1)
        var accepted = false
        runCatching {
            SwingUtilities.invokeLater {
                try {
                    accepted = DesktopApplicationExit.request()
                } finally {
                    done.countDown()
                }
            }
        }.onFailure { done.countDown() }
        val completedOnEdt = runCatching { done.await(3_000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (completedOnEdt && accepted) {
            runCatching { Thread.sleep(8_000L) }
        }
        runCatching { DesktopStorage.flushAll() }
        exitProcess(0)
    }.apply {
        isDaemon = true
        name = threadName
    }.start()
}

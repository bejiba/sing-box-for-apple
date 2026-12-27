package com.zsheep.box.hotspot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
) {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * Maintains a single persistent `su` shell session to avoid spawning a new su process per command.
 * All calls are serialized via a Mutex and bounded by a per-command timeout.
 */
class RootShellExecutor {
    private val mutex = Mutex()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var stderrReader: BufferedReader? = null
    private var cachedCaps: RootCapabilities? = null

    suspend fun exec(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                execLocked(command, timeoutMs)
            }
        }

    suspend fun probeCapabilities(forceRefresh: Boolean = false): RootCapabilities =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!forceRefresh) {
                    cachedCaps?.let { return@withLock it }
                }
                val idRes = execLocked("id -u", 5_000L)
                if (!idRes.isSuccess || idRes.stdout.trim() != "0") {
                    val caps = RootCapabilities(
                        rootAvailable = false,
                        detail = if (idRes.timedOut) {
                            "su timed out (permission denied or awaiting prompt)"
                        } else {
                            idRes.stderr.ifBlank { "root unavailable (exit=${idRes.exitCode})" }
                        },
                    )
                    cachedCaps = caps
                    return@withLock caps
                }

                val probeCmd = """
                    pick_bin() {
                      for b in "${'$'}@"; do
                        if command -v "${'$'}b" >/dev/null 2>&1; then
                          command -v "${'$'}b"
                          return 0
                        fi
                      done
                      return 1
                    }
                    IPT="${'$'}(pick_bin iptables-nft iptables iptables-legacy || true)"
                    IP6T="${'$'}(pick_bin ip6tables-nft ip6tables ip6tables-legacy || true)"
                    HAS_REDIR=0
                    if [ -r /proc/net/ip_tables_targets ] && grep -q '^REDIRECT${'$'}' /proc/net/ip_tables_targets 2>/dev/null; then
                      HAS_REDIR=1
                    elif [ -n "${'$'}IPT" ]; then
                      TEST_CH="SB_PROBE_${'$'}${'$'}"
                      "${'$'}IPT" -t nat -N "${'$'}TEST_CH" >/dev/null 2>&1 || true
                      if "${'$'}IPT" -t nat -A "${'$'}TEST_CH" -p tcp -j REDIRECT --to-ports 7892 >/dev/null 2>&1; then
                        HAS_REDIR=1
                      fi
                      "${'$'}IPT" -t nat -F "${'$'}TEST_CH" >/dev/null 2>&1 || true
                      "${'$'}IPT" -t nat -X "${'$'}TEST_CH" >/dev/null 2>&1 || true
                    fi
                    echo "IPT=${'$'}IPT"
                    echo "IP6T=${'$'}IP6T"
                    echo "HAS_REDIR=${'$'}HAS_REDIR"
                """.trimIndent()

                val capRes = execLocked(probeCmd, 8_000L)
                val map = HashMap<String, String>()
                capRes.stdout.lineSequence().forEach { line ->
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                }
                val iptBin = map["IPT"].orEmpty()
                val ip6tBin = map["IP6T"].orEmpty()
                val hasRedir = map["HAS_REDIR"] == "1"
                val caps = RootCapabilities(
                    rootAvailable = true,
                    iptablesBinary = iptBin,
                    ip6tablesBinary = ip6tBin,
                    hasXtRedirect = hasRedir,
                    hasIp6Tables = ip6tBin.isNotEmpty(),
                    detail = "uid=0 ipt=$iptBin redir=$hasRedir ip6t=${ip6tBin.isNotEmpty()}",
                )
                cachedCaps = caps
                caps
            }
        }

    fun close() {
        closeProcessLocked()
    }

    private fun execLocked(command: String, timeoutMs: Long): ShellResult {
        if (!ensureShellLocked()) {
            return ShellResult(exitCode = -1, stdout = "", stderr = "Failed to start su shell")
        }
        val w = writer ?: return ShellResult(-1, "", "su stdin unavailable")
        val r = reader ?: return ShellResult(-1, "", "su stdout unavailable")
        val er = stderrReader

        val token = "SB_END_${UUID.randomUUID().toString().replace("-", "")}"
        val stdoutBuf = StringBuilder()
        val stderrBuf = StringBuilder()
        val timedOutRef = AtomicReference(false)
        val exitCodeRef = AtomicReference(-1)
        val readerDone = AtomicBoolean(false)

        return try {
            // Drain any stale stderr before running
            if (er != null) {
                while (er.ready()) {
                    er.readLine() ?: break
                }
            }

            w.write(command)
            if (!command.endsWith('\n')) w.newLine()
            w.write("echo \"$token:\$?\"")
            w.newLine()
            w.flush()

            val readerThread = Thread {
                try {
                    while (true) {
                        val line = r.readLine() ?: break
                        val markerIdx = line.indexOf("$token:")
                        if (markerIdx >= 0) {
                            if (markerIdx > 0) {
                                stdoutBuf.appendLine(line.substring(0, markerIdx))
                            }
                            val codeStr = line.substring(markerIdx + token.length + 1).trim()
                            exitCodeRef.set(codeStr.toIntOrNull() ?: 0)
                            break
                        }
                        stdoutBuf.appendLine(line)
                    }
                } catch (_: Throwable) {
                } finally {
                    readerDone.set(true)
                }
            }.apply {
                isDaemon = true
                start()
            }

            val stderrThread = if (er != null) {
                Thread {
                    try {
                        while (!readerDone.get() || er.ready()) {
                            if (er.ready()) {
                                val line = er.readLine() ?: break
                                stderrBuf.appendLine(line)
                            } else {
                                Thread.sleep(15L)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            } else {
                null
            }

            readerThread.join(timeoutMs)
            if (readerThread.isAlive) {
                timedOutRef.set(true)
                closeProcessLocked()
            }
            stderrThread?.join(150L)

            ShellResult(
                exitCode = if (timedOutRef.get()) -1 else exitCodeRef.get(),
                stdout = stdoutBuf.toString().trimEnd(),
                stderr = stderrBuf.toString().trimEnd(),
                timedOut = timedOutRef.get(),
            )
        } catch (t: Throwable) {
            closeProcessLocked()
            ShellResult(
                exitCode = -1,
                stdout = stdoutBuf.toString().trimEnd(),
                stderr = t.message ?: t.javaClass.simpleName,
            )
        }
    }

    private fun ensureShellLocked(): Boolean {
        val current = process
        if (current != null) {
            val alive = runCatching {
                current.exitValue()
                false
            }.getOrDefault(true)
            if (alive) return true
            closeProcessLocked()
        }

        return runCatching {
            val proc = ProcessBuilder("su")
                .redirectErrorStream(false)
                .start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
            reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
            stderrReader = BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8))
            true
        }.getOrDefault(false)
    }

    private fun closeProcessLocked() {
        runCatching { writer?.write("exit\n"); writer?.flush() }
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        runCatching { stderrReader?.close() }
        runCatching {
            val proc = process
            if (proc != null) {
                if (!proc.waitFor(250L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
        writer = null
        reader = null
        stderrReader = null
        process = null
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 10_000L
    }
}

package com.zsheep.box.hotspot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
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
    private var cachedHotspotIface: String = ""

    suspend fun exec(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                execLocked(command, timeoutMs)
            }
        }

    suspend fun probeCapabilities(
        forceRefresh: Boolean = false,
        helperBinaryPath: String = "",
        hotspotIface: String = "",
        tproxyPort: Int = HotspotShareConfig.DEFAULT_TPROXY_PORT,
        redirPort: Int = HotspotShareConfig.DEFAULT_REDIR_PORT,
    ): RootCapabilities = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!forceRefresh && cachedHotspotIface == hotspotIface) {
                cachedCaps?.let { return@withLock it }
            }

            // 1. Check helper ELF existence & magic header locally first
            val rawHelperPath = helperBinaryPath.trim()
            val safeHelperPath = rawHelperPath
                .takeIf { it.isNotEmpty() && HotspotInterfaceMatcher.isSafeAbsolutePath(it) }
                .orEmpty()
            var localElfOk = false
            var helperDetail = when {
                rawHelperPath.isEmpty() -> "empty path"
                safeHelperPath.isEmpty() -> "unsafe path: $rawHelperPath"
                else -> "missing at $rawHelperPath"
            }
            if (safeHelperPath.isNotEmpty()) {
                val f = File(safeHelperPath)
                if (f.exists() && f.length() > 4) {
                    val isElf = runCatching {
                        f.inputStream().use { ins ->
                            val magic = ByteArray(4)
                            ins.read(magic) == 4 &&
                                magic[0] == 0x7f.toByte() &&
                                magic[1] == 'E'.code.toByte() &&
                                magic[2] == 'L'.code.toByte() &&
                                magic[3] == 'F'.code.toByte()
                        }
                    }.getOrDefault(false)
                    localElfOk = isElf && f.canExecute()
                    helperDetail = when {
                        !isElf -> "not an ELF binary"
                        !f.canExecute() -> "not executable"
                        else -> "ELF ready (${f.length() / 1024}KB)"
                    }
                } else if (f.exists()) {
                    helperDetail = "empty file (${f.length()}B)"
                }
            }

            val idRes = execLocked("id -u", 5_000L)
            if (!idRes.isSuccess || idRes.stdout.trim() != "0") {
                val report = TProxyAdmissionReport(
                    hasRootUid0 = false,
                    hasHelperBinary = false,
                    helperBinaryDetail = helperDetail,
                    detail = if (idRes.timedOut) {
                        "su timed out (permission denied or awaiting prompt)"
                    } else {
                        idRes.stderr.ifBlank { "root unavailable (exit=${idRes.exitCode})" }
                    },
                )
                val caps = RootCapabilities(report)
                cachedCaps = caps
                cachedHotspotIface = hotspotIface
                return@withLock caps
            }

            val safeIface = hotspotIface.trim().takeIf { HotspotInterfaceMatcher.isValidIfaceName(it) }.orEmpty()
            val safeTProxyPort = if (HotspotInterfaceMatcher.isValidPort(tproxyPort)) tproxyPort else HotspotShareConfig.DEFAULT_TPROXY_PORT
            val safeRedirPort = if (HotspotInterfaceMatcher.isValidPort(redirPort)) redirPort else HotspotShareConfig.DEFAULT_REDIR_PORT
            val tableId = HotspotFirewallBuilder.ROUTE_TABLE_ID
            val prio = HotspotFirewallBuilder.IP_RULE_PRIORITY
            val tproxyMark = "${HotspotFirewallBuilder.MARK_TPROXY_HEX}/${HotspotFirewallBuilder.MARK_MASK_FULL}"
            val bypassMark = "${HotspotFirewallBuilder.MARK_BYPASS_HEX}/${HotspotFirewallBuilder.MARK_MASK_FULL}"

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
                HELPER_RUN_OK=0
                HELPER_RUN_ERR=""
                if [ -n '$safeHelperPath' ] && [ -x '$safeHelperPath' ]; then
                  if HELPER_RUN_ERR="${'$'}('$safeHelperPath' version 2>&1 >/dev/null)"; then
                    HELPER_RUN_OK=1
                  else
                    HELPER_RUN_ERR="${'$'}(echo "${'$'}HELPER_RUN_ERR" | head -n 1)"
                  fi
                fi

                IPT="${'$'}(pick_bin iptables-nft iptables iptables-legacy || true)"
                IP6T="${'$'}(pick_bin ip6tables-nft ip6tables ip6tables-legacy || true)"
                HAS_NAT=0
                HAS_MANGLE=0
                HAS_REDIR=0
                HAS_TPROXY=0
                HAS_MARK=0
                HAS_POLICY_ROUTE=0
                CAN_IP_FWD=0
                CAN_RP_FILTER=0
                OFFLOAD_STATUS="unknown"

                if [ -n "${'$'}IPT" ]; then
                  if "${'$'}IPT" -t nat -S >/dev/null 2>&1; then
                    HAS_NAT=1
                  fi
                  if "${'$'}IPT" -t mangle -S >/dev/null 2>&1; then
                    HAS_MANGLE=1
                  fi

                  # xt_REDIRECT probe
                  if [ "${'$'}HAS_NAT" = "1" ]; then
                    if [ -r /proc/net/ip_tables_targets ] && grep -q '^REDIRECT${'$'}' /proc/net/ip_tables_targets 2>/dev/null; then
                      HAS_REDIR=1
                    else
                      TC="SB_PR_R_${'$'}${'$'}"
                      "${'$'}IPT" -t nat -N "${'$'}TC" >/dev/null 2>&1 || true
                      if "${'$'}IPT" -t nat -A "${'$'}TC" -p tcp -j REDIRECT --to-ports $safeRedirPort >/dev/null 2>&1; then
                        HAS_REDIR=1
                      fi
                      "${'$'}IPT" -t nat -F "${'$'}TC" >/dev/null 2>&1 || true
                      "${'$'}IPT" -t nat -X "${'$'}TC" >/dev/null 2>&1 || true
                    fi
                  fi

                  # xt_TPROXY probe
                  if [ "${'$'}HAS_MANGLE" = "1" ]; then
                    if [ -r /proc/net/ip_tables_targets ] && grep -q '^TPROXY${'$'}' /proc/net/ip_tables_targets 2>/dev/null; then
                      HAS_TPROXY=1
                    else
                      TC="SB_PR_T_${'$'}${'$'}"
                      "${'$'}IPT" -t mangle -N "${'$'}TC" >/dev/null 2>&1 || true
                      if "${'$'}IPT" -t mangle -A "${'$'}TC" -p udp -j TPROXY --on-port $safeTProxyPort --on-ip 0.0.0.0 --tproxy-mark $tproxyMark >/dev/null 2>&1; then
                        HAS_TPROXY=1
                      fi
                      "${'$'}IPT" -t mangle -F "${'$'}TC" >/dev/null 2>&1 || true
                      "${'$'}IPT" -t mangle -X "${'$'}TC" >/dev/null 2>&1 || true
                    fi

                    # xt_mark probe (anti-loop rule)
                    TC="SB_PR_M_${'$'}${'$'}"
                    "${'$'}IPT" -t mangle -N "${'$'}TC" >/dev/null 2>&1 || true
                    if "${'$'}IPT" -t mangle -A "${'$'}TC" -m mark --mark $bypassMark -j RETURN >/dev/null 2>&1; then
                      HAS_MARK=1
                    fi
                    "${'$'}IPT" -t mangle -F "${'$'}TC" >/dev/null 2>&1 || true
                    "${'$'}IPT" -t mangle -X "${'$'}TC" >/dev/null 2>&1 || true
                  fi
                fi

                # Policy routing probe (ip rule fwmark + local route in temp table)
                if command -v ip >/dev/null 2>&1; then
                  PT_TBL=2099
                  PT_PRIO=9099
                  if ip route replace local 0.0.0.0/0 dev lo table "${'$'}PT_TBL" >/dev/null 2>&1 \
                    && ip rule add fwmark $tproxyMark lookup "${'$'}PT_TBL" priority "${'$'}PT_PRIO" >/dev/null 2>&1; then
                    HAS_POLICY_ROUTE=1
                  fi
                  ip rule del fwmark $tproxyMark lookup "${'$'}PT_TBL" priority "${'$'}PT_PRIO" >/dev/null 2>&1 || true
                  ip route flush table "${'$'}PT_TBL" >/dev/null 2>&1 || true
                fi

                # Kernel sysctl probes (read current value & verify write with exact same value)
                CUR_FWD="${'$'}(sysctl -n net.ipv4.ip_forward 2>/dev/null || true)"
                if [ -n "${'$'}CUR_FWD" ] && sysctl -w "net.ipv4.ip_forward=${'$'}CUR_FWD" >/dev/null 2>&1; then
                  CAN_IP_FWD=1
                fi
                CUR_RP_ALL="${'$'}(sysctl -n net.ipv4.conf.all.rp_filter 2>/dev/null || true)"
                if [ -n "${'$'}CUR_RP_ALL" ] && sysctl -w "net.ipv4.conf.all.rp_filter=${'$'}CUR_RP_ALL" >/dev/null 2>&1; then
                  CAN_RP_FILTER=1
                  if [ -n '$safeIface' ] && [ -e "/proc/sys/net/ipv4/conf/$safeIface/rp_filter" ]; then
                    CUR_RP_HS="${'$'}(sysctl -n "net.ipv4.conf.$safeIface.rp_filter" 2>/dev/null || true)"
                    if [ -n "${'$'}CUR_RP_HS" ] && ! sysctl -w "net.ipv4.conf.$safeIface.rp_filter=${'$'}CUR_RP_HS" >/dev/null 2>&1; then
                      CAN_RP_FILTER=0
                    fi
                  fi
                fi

                OFFLOAD_STATUS="${'$'}(settings get global tether_offload_disabled 2>/dev/null || echo unknown)"
                echo "HELPER_RUN_OK=${'$'}HELPER_RUN_OK"
                echo "HELPER_RUN_ERR=${'$'}HELPER_RUN_ERR"
                echo "IPT=${'$'}IPT"
                echo "IP6T=${'$'}IP6T"
                echo "HAS_NAT=${'$'}HAS_NAT"
                echo "HAS_MANGLE=${'$'}HAS_MANGLE"
                echo "HAS_REDIR=${'$'}HAS_REDIR"
                echo "HAS_TPROXY=${'$'}HAS_TPROXY"
                echo "HAS_MARK=${'$'}HAS_MARK"
                echo "HAS_POLICY_ROUTE=${'$'}HAS_POLICY_ROUTE"
                echo "CAN_IP_FWD=${'$'}CAN_IP_FWD"
                echo "CAN_RP_FILTER=${'$'}CAN_RP_FILTER"
                echo "OFFLOAD_STATUS=${'$'}OFFLOAD_STATUS"
            """.trimIndent()

            val capRes = execLocked(probeCmd, 10_000L)
            val map = HashMap<String, String>()
            capRes.stdout.lineSequence().forEach { line ->
                val idx = line.indexOf('=')
                if (idx > 0) {
                    map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                }
            }

            val helperRunOk = map["HELPER_RUN_OK"] == "1"
            val helperRunErr = map["HELPER_RUN_ERR"].orEmpty()
            val finalHelperOk = localElfOk && helperRunOk
            val finalHelperDetail = when {
                finalHelperOk -> helperDetail
                localElfOk && !helperRunOk -> if (helperRunErr.isNotBlank()) {
                    "ELF found, version failed: $helperRunErr"
                } else {
                    "ELF found, version failed under su"
                }
                else -> helperDetail
            }
            val iptBin = map["IPT"].orEmpty()
            val ip6tBin = map["IP6T"].orEmpty()
            val report = TProxyAdmissionReport(
                hasRootUid0 = true,
                hasHelperBinary = finalHelperOk,
                helperBinaryDetail = finalHelperDetail,
                iptablesBinary = iptBin,
                ip6tablesBinary = ip6tBin,
                hasNatTable = map["HAS_NAT"] == "1",
                hasMangleTable = map["HAS_MANGLE"] == "1",
                hasXtRedirect = map["HAS_REDIR"] == "1",
                hasXtTProxy = map["HAS_TPROXY"] == "1",
                hasXtMark = map["HAS_MARK"] == "1",
                hasPolicyRouting = map["HAS_POLICY_ROUTE"] == "1",
                canIpForward = map["CAN_IP_FWD"] == "1",
                canDisableRpFilter = map["CAN_RP_FILTER"] == "1",
                tetherOffloadStatus = map["OFFLOAD_STATUS"].orEmpty().ifBlank { "unknown" },
                hasIp6Tables = ip6tBin.isNotEmpty(),
                detail = "uid=0 helper=$finalHelperOk ipt=$iptBin nat=${map["HAS_NAT"]} mangle=${map["HAS_MANGLE"]} redir=${map["HAS_REDIR"]} tproxy=${map["HAS_TPROXY"]} mark=${map["HAS_MARK"]} iprule=${map["HAS_POLICY_ROUTE"]} tbl=$tableId prio=$prio",
            )
            val caps = RootCapabilities(report)
            cachedCaps = caps
            cachedHotspotIface = hotspotIface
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

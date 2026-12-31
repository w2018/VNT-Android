package com.w2018.vnt.android.core

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/** App 侧实测在线节点虚拟 IP 延迟（ICMP Echo），不依赖核心路由 RTT */
object IcmpPinger {

    private const val DEFAULT_TIMEOUT_MS = 1000

    data class Result(val rttMs: Int?, val timeout: Boolean)

    fun ping(ip: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Result {
        val addr = try {
            InetAddress.getByName(ip)
        } catch (_: Exception) {
            return Result(null, false)
        }
        if (addr !is Inet4Address) return Result(null, false)

        val viaSocket = try {
            pingWithIcmpSocket(addr, timeoutMs)
        } catch (_: Throwable) {
            IcmpSocketResult(null, supported = false)
        }
        if (viaSocket.supported) {
            return Result(viaSocket.rttMs, viaSocket.rttMs == null)
        }

        // 个别系统限制普通 App 使用非特权 ICMP socket 时，回退系统 ping 命令
        val viaBinary = pingWithBinary(ip, timeoutMs)
        return if (viaBinary != null) Result(viaBinary, false) else Result(null, true)
    }

    private data class IcmpSocketResult(val rttMs: Int?, val supported: Boolean)

    private fun pingWithIcmpSocket(addr: Inet4Address, timeoutMs: Int): IcmpSocketResult {
        var fd: FileDescriptor? = null
        var sent = false
        try {
            fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
            val seq = (System.nanoTime() and 0xFFFFL).toInt()
            val token = ByteArray(16).also { buf ->
                val seed = System.nanoTime() xor (seq.toLong() shl 32)
                for (i in buf.indices) {
                    buf[i] = ((seed ushr ((i % 8) * 8)) and 0xFF).toByte()
                }
            }
            val packet = buildIcmpEcho(seq, token)
            val startNs = System.nanoTime()
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            Os.sendto(fd, packet, 0, packet.size, 0, addr, 0)
            sent = true

            val buf = ByteArray(128)
            val pfd = StructPollfd().apply {
                this.fd = fd
                events = OsConstants.POLLIN.toShort()
            }
            while (true) {
                val remain = (deadline - SystemClock.elapsedRealtime()).toInt()
                if (remain <= 0) return IcmpSocketResult(null, supported = true)
                val n = Os.poll(arrayOf(pfd), remain)
                if (n <= 0) {
                    if (n == 0) return IcmpSocketResult(null, supported = true)
                    continue
                }
                val len = Os.recvfrom(fd, buf, 0, buf.size, 0, InetSocketAddress(0))
                if (len >= 8 + token.size) {
                    val type = buf[0].toInt() and 0xFF
                    val rseq = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                    if (type == 0 && rseq == seq && matchesToken(buf, 8, token)) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                        return IcmpSocketResult(max(1, elapsedMs.roundToInt()), supported = true)
                    }
                }
            }
        } catch (_: Throwable) {
            if (!sent) return IcmpSocketResult(null, supported = false)
            return IcmpSocketResult(null, supported = true)
        } finally {
            if (fd != null) {
                try {
                    Os.close(fd)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun buildIcmpEcho(seq: Int, token: ByteArray): ByteArray {
        val size = 8 + token.size
        val p = ByteArray(size)
        p[0] = 8 // Echo request
        p[1] = 0
        p[4] = ((osPid() ushr 8) and 0xFF).toByte()
        p[5] = (osPid() and 0xFF).toByte()
        p[6] = ((seq ushr 8) and 0xFF).toByte()
        p[7] = (seq and 0xFF).toByte()
        System.arraycopy(token, 0, p, 8, token.size)
        val sum = checksum(p)
        p[2] = ((sum ushr 8) and 0xFF).toByte()
        p[3] = (sum and 0xFF).toByte()
        return p
    }

    private fun matchesToken(buf: ByteArray, offset: Int, token: ByteArray): Boolean {
        if (offset + token.size > buf.size) return false
        for (i in token.indices) {
            if (buf[offset + i] != token[i]) return false
        }
        return true
    }

    private fun checksum(data: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i + 1 < data.size) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < data.size) sum += (data[i].toInt() and 0xFF) shl 8
        while ((sum ushr 16) != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private fun osPid(): Int = try {
        android.os.Process.myPid() and 0xFFFF
    } catch (_: Throwable) {
        0
    }

    private fun pingWithBinary(ip: String, timeoutMs: Int): Int? {
        var process: Process? = null
        try {
            process = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "1", ip)
                .redirectErrorStream(true)
                .start()
            val waitMs = timeoutMs.toLong() + 500L
            if (!process.waitFor(waitMs, TimeUnit.MILLISECONDS)) {
                process.destroy()
                return null
            }
            val out = process.inputStream.bufferedReader().use { it.readText() }
            if (process.exitValue() != 0) return null
            val m = Regex("""time[=<]\s*(\d+(?:\.\d+)?)\s*ms""").find(out) ?: return null
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            return max(1, v.roundToInt())
        } catch (_: Throwable) {
            return null
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }
}

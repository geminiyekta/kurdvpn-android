package com.v2ray.ang.ui.kurdvpn

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Opt-in connectivity/transfer probe via an already running local SOCKS5.
 * Does not start an engine, does not test the raw endpoint and never falls back
 * to a direct connection if the SOCKS5 listener is absent.
 * RTT is HTTPS request latency, NOT ICMP ping. Speed is a short transfer sample.
 */
internal object ManualProbe {
    data class Measurement(
        val verdict: ProfilePolicy.Verdict,
        val latencyMs: Long?,
        val kbps: Double?,
        val httpCode: Int?,
        val detail: String
    )

    fun test(socksPort: Int, speed: Boolean = false): Measurement {
        require(socksPort in 1..65535)
        val endpoint = if (speed) "https://speed.cloudflare.com/__down?bytes=131072" else "https://www.facebook.com/"
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        val start = System.nanoTime()
        var conn: HttpURLConnection? = null
        try {
            conn = URL(endpoint).openConnection(proxy) as HttpURLConnection
            conn.connectTimeout = 7000
            conn.readTimeout = 9000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "KurdVPN-Android-Pro/0.3")
            val code = conn.responseCode
            val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            val verdict = ProfilePolicy.verdictForHttp(code)
            if (!speed || verdict != ProfilePolicy.Verdict.REACHABLE) {
                return Measurement(verdict, millis, null, code,
                    if (code in 400..599) "پاسخ HTTP $code دریافت شد؛ سایت درخواست را رد کرد" else "HTTPS پاسخ $code")
            }
            val buffer = ByteArray(4096)
            var bytes = 0
            conn.inputStream.use { input ->
                while (bytes < 131072) {
                    val count = input.read(buffer, 0, minOf(buffer.size, 131072 - bytes))
                    if (count < 0) break
                    bytes += count
                }
            }
            val duration = maxOf(1, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
            val rate = (bytes * 8.0) / duration // kilobits / second (1000-base)
            return Measurement(verdict, millis, rate, code, "${bytes / 1024} KiB در ${duration} ms")
        } catch (_: SocketTimeoutException) {
            return Measurement(ProfilePolicy.Verdict.TIMEOUT, null, null, null, "مهلت پاسخ تمام شد")
        } catch (e: IOException) {
            // Deliberately do not expose credentials or URLs in exception messages.
            return Measurement(ProfilePolicy.Verdict.ERROR, null, null, null,
                "تونل SOCKS پاسخ معتبر نداد (${e.javaClass.simpleName})")
        } finally { conn?.disconnect() }
    }
}

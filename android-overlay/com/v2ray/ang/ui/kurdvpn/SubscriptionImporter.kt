package com.v2ray.ang.ui.kurdvpn

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Opt-in independent HTTPS subscription import; never disables TLS verification. */
internal object SubscriptionImporter {
    fun fetch(url: String): List<String> {
        val parsed = URL(url.trim())
        require(parsed.protocol.equals("https", true)) { "فقط اشتراک HTTPS مجاز است" }
        require(parsed.userInfo == null) { "اطلاعات کاربری را در URL قرار ندهید" }
        val conn = parsed.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 9000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "KurdVPN-Android/0.3")
        try {
            require(conn.responseCode in 200..299) { "دریافت اشتراک ناموفق: HTTP ${conn.responseCode}" }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val chunk = ByteArray(8192)
                while (true) {
                    val got = input.read(chunk)
                    if (got < 0) break
                    require(out.size() + got <= 3_000_000) { "حجم اشتراک بیش از حد مجاز است" }
                    out.write(chunk, 0, got)
                }
            }
            val plain = out.toString("UTF-8")
            ProfilePolicy.extractLinks(plain).takeIf { it.isNotEmpty() }?.let { return it }
            val compact = plain.filterNot(Char::isWhitespace)
            if (compact.length !in 24..3_000_000) return emptyList()
            return try {
                ProfilePolicy.extractLinks(String(Base64.decode(compact, Base64.DEFAULT), Charsets.UTF_8))
            } catch (_: Exception) { emptyList() }
        } finally { conn.disconnect() }
    }
}

package com.v2ray.ang.ui.kurdvpn

/** Pure JVM logic shared by UI, storage and tests. No Android dependency. */
internal object ProfilePolicy {
    enum class Mode { XRAY, WHITE_DNS, DUAL }
    enum class Verdict { UNTESTED, REACHABLE, REJECTED, TIMEOUT, ERROR }

    fun extractLinks(input: String, limit: Int = 1000): List<String> {
        require(limit in 1..5000)
        val rx = Regex("(?i)(?:vless|vmess|trojan|ss)://[^\\s<>\\\"'`]+")
        return rx.findAll(input)
            .map { it.value.trim().trimEnd(')', ']', ',', ';') }
            .filter { it.length in 12..12000 }
            .distinct()
            .take(limit)
            .toList()
    }

    fun protocol(uri: String): String = uri.substringBefore("://", "UNKNOWN").uppercase()

    fun cleanGroup(value: String): String = value.trim().replace(Regex("\\s+"), " ").take(40)

    fun allowDomain(value: String): Boolean {
        val hostname = value.trim().lowercase()
        if (hostname.length !in 4..253 || !hostname.contains('.')) return false
        return hostname.split('.').all { segment ->
            segment.length in 1..63 && segment.first().isLetterOrDigit() && segment.last().isLetterOrDigit() &&
                segment.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    fun safeServerLabel(uri: String): String {
        val name = uri.substringAfter('#', "").take(72)
        if (name.isNotBlank()) return try {
            java.net.URLDecoder.decode(name, "UTF-8").take(60)
        } catch (_: Exception) { name }
        return "${protocol(uri)} • پروفایل"
    }

    fun verdictForHttp(status: Int): Verdict = when (status) {
        in 200..399 -> Verdict.REACHABLE
        in 400..599 -> Verdict.REJECTED // tunnel may work; target denied the request
        else -> Verdict.ERROR
    }

    /** Matching domain policy; never substring-match evilfacebook.com. */
    fun matchesDomain(host: String, domain: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        val d = domain.lowercase().trimEnd('.')
        return allowDomain(d) && (h == d || h.endsWith(".$d"))
    }
}

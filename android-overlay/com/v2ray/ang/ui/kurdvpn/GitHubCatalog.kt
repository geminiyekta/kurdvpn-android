package com.v2ray.ang.ui.kurdvpn

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Public GitHub discovery. Nothing is executed from the retrieved content. */
internal object GitHubCatalog {
    data class Source(val title: String, val url: String)
    data class Repository(val fullName: String, val branch: String, val description: String)

    val featured = listOf(
        Source("Alirewa • کانفیگ‌های عمومی", "https://raw.githubusercontent.com/Alirewa/V2ray-Configs/main/config.txt"),
        Source("chaishpish • اشتراک عمومی", "https://raw.githubusercontent.com/chaishpish/free_server_v2ray/main/@TFMTProto")
    )

    private fun get(url: String, maxBytes: Int = 2_500_000): String {
        val parsed = URL(url)
        require(parsed.protocol == "https") { "فقط HTTPS مجاز است" }
        require(parsed.host == "api.github.com" || parsed.host == "raw.githubusercontent.com") {
            "فقط دامنه‌های معتبر GitHub مجازند"
        }
        val conn = parsed.openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 12000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "KurdVPN-Android/0.2")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = conn.responseCode
            if (code == 403 || code == 429) error("محدودیت درخواست‌های GitHub؛ بعداً دوباره امتحان کنید")
            if (code !in 200..299) error("GitHub HTTP $code")
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    if (out.size() + count > maxBytes) error("فایل GitHub بیش‌ازحد بزرگ است")
                    out.write(buf, 0, count)
                }
            }
            return out.toString("UTF-8")
        } finally { conn.disconnect() }
    }

    fun searchRepos(term: String): List<Repository> {
        val query = URLEncoder.encode("${term.trim()} v2ray configs", "UTF-8")
        val root = JSONObject(get("https://api.github.com/search/repositories?q=$query&sort=updated&per_page=12"))
        val arr = root.optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("full_name")
            if (!name.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) return@mapNotNull null
            Repository(name, o.optString("default_branch", "main"), o.optString("description").take(110))
        }
    }

    fun fromRepo(repo: Repository): List<String> {
        require(repo.fullName.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        val encodedBranch = URLEncoder.encode(repo.branch, "UTF-8")
        val tree = JSONObject(get("https://api.github.com/repos/${repo.fullName}/git/trees/$encodedBranch?recursive=1", 4_000_000))
        val arr = tree.optJSONArray("tree") ?: JSONArray()
        val paths = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val path = o.optString("path")
            if (o.optString("type") != "blob" || !path.matches(Regex("[A-Za-z0-9_./@+ -]+"))) return@mapNotNull null
            if (!path.endsWith(".txt", true) && !path.endsWith(".conf", true) && !path.endsWith(".list", true)) return@mapNotNull null
            if (o.optLong("size", 0) > 1_500_000) return@mapNotNull null
            path
        }.sortedByDescending { path ->
            listOf("vless", "vmess", "trojan", "config", "sub", "free", "node").count { path.contains(it, true) }
        }.take(3)
        return paths.flatMap { p ->
            val encodedPath = p.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            try { extract(get("https://raw.githubusercontent.com/${repo.fullName}/$encodedBranch/$encodedPath")) }
            catch (_: Exception) { emptyList() }
        }.distinct().take(500)
    }

    /** Strictly text extraction: never parse remote JSON as commands or execute content. */
    fun extract(text: String): List<String> {
        val pattern = Regex("(?i)(?:vless|vmess|trojan|ss)://[^\\s<>\\\"'`]+")
        fun matches(value: String): List<String> = pattern.findAll(value)
            .map { it.value.trim().trimEnd(')', ',', ';', ']', '.') }
            .filter { it.length in 12..12000 }.distinct().take(800).toList()
        val plain = matches(text)
        if (plain.isNotEmpty()) return plain
        // Some subscriptions are a single base64-encoded concatenation of share links.
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.length < 24 || compact.length > 3_000_000) return emptyList()
        return try {
            val decoded = String(Base64.decode(compact, Base64.DEFAULT), StandardCharsets.UTF_8)
            matches(decoded)
        } catch (_: Exception) { emptyList() }
    }

    fun fromSource(source: Source): List<String> = extract(get(source.url))
}

package com.ghani.audiocast

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Mencari ID video YouTube dari judul lagu yang sedang diputar di Android.
 * Aplikasi YouTube menaruh judul video apa adanya di media session, jadi pencocokan judul + durasi cukup akurat.
 */
object YouTube {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "yt-find").apply { isDaemon = true } }

    fun isYouTubePackage(pkg: String) =
        pkg.contains("youtube", true) || pkg.contains("newpipe", true) || pkg.contains("tubular", true)

    fun findAsync(title: String, artist: String, durMs: Long, done: (String?) -> Unit) {
        pool.execute {
            val id = try { findVideoId(title, artist, durMs) } catch (_: Throwable) { null }
            try { done(id) } catch (_: Throwable) { }
        }
    }

    fun findVideoId(title: String, artist: String, durMs: Long): String? {
        for (q in listOf("$title $artist".trim(), title).distinct()) {
            val html = runCatching { fetch(q) }.getOrNull() ?: continue
            parseBest(html, title, durMs)?.let { return it }
        }
        return null
    }

    private fun fetch(q: String): String? {
        val u = "https://www.youtube.com/results?hl=en&sp=EgIQAQ%253D%253D&search_query=" + URLEncoder.encode(q, "UTF-8")
        val c = URL(u).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 6000; c.readTimeout = 9000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
            if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** Ambil blok JSON "ytInitialData" dari HTML hasil pencarian. */
    private fun extractData(html: String): JSONObject? {
        val k = html.indexOf("ytInitialData")
        if (k < 0) return null
        val start = html.indexOf('{', k)
        if (start < 0) return null
        var depth = 0; var inStr = false; var esc = false
        for (i in start until html.length) {
            val ch = html[i]
            if (inStr) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
            } else when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return JSONObject(html.substring(start, i + 1)) }
            }
        }
        return null
    }

    private fun collect(o: Any?, out: MutableList<JSONObject>) {
        when (o) {
            is JSONObject -> {
                o.optJSONObject("videoRenderer")?.let { out.add(it) }
                val ks = o.keys()
                while (ks.hasNext()) collect(o.opt(ks.next() as String), out)
            }
            is JSONArray -> for (i in 0 until o.length()) collect(o.opt(i), out)
        }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}\s]"""), " ").replace(Regex("""\s+"""), " ").trim()

    private fun secs(t: String): Long? {
        val p = t.trim().split(":").map { it.toLongOrNull() ?: return null }
        return when (p.size) { 2 -> p[0] * 60 + p[1]; 3 -> p[0] * 3600 + p[1] * 60 + p[2]; else -> null }
    }

    fun parseBest(html: String, title: String, durMs: Long): String? {
        val data = extractData(html) ?: return null
        val list = ArrayList<JSONObject>(); collect(data, list)
        val target = norm(title)
        var best: String? = null; var bestScore = Double.MAX_VALUE
        for (r in list) {
            val id = r.optString("videoId"); if (id.length != 11) continue
            val len = secs(r.optJSONObject("lengthText")?.optString("simpleText") ?: "") ?: continue // lewati siaran langsung
            val name = norm(r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: "")
            val ts = when { name == target -> 0.0; name.contains(target) || target.contains(name) -> 1.0; else -> 9.0 }
            val diff = if (durMs > 0) abs(len - durMs / 1000.0) else 0.0
            if (ts > 1.0 || diff > 15) continue
            val score = ts * 10 + diff
            if (score < bestScore) { bestScore = score; best = id }
        }
        return best
    }
}

package com.ghani.audiocast

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Lirik sinkron dari beberapa penyedia. Diambil di sisi Android (yang punya internet),
 * lalu dikirim ke iPhone lewat WebSocket.
 *
 * Endpoint mengikuti proyek open-source YouLy+ / Better Lyrics / Metrolist.
 * Penyedia yang butuh login/captcha atau hanya punya teks tanpa waktu (BetterLyrics, YouTube, Genius)
 * sengaja tidak dipasang.
 */
object Lyrics {
    class Word(val t: Long, val e: Long, val s: String)
    class Line(val t: Long, val e: Long, val s: String, val agent: Int = 0, val words: List<Word>? = null)
    class Result(val lines: List<Line>, val source: String)

    /** id -> nama tampilan. Urutan = prioritas pada mode "auto" (yang punya waktu per kata didahulukan). */
    val PROVIDERS: Map<String, String> = linkedMapOf(
        "lyricsplus" to "LyricsPlus",
        "qq" to "BetterLyrics Portato (QQ)",
        "lrcred" to "lrc.red (BiniLyrics)",
        "unison" to "Unison",
        "lrclib" to "LRCLIB",
        "kugou" to "KuGou",
    )

    private val UA = "AudioCast/${BuildConfig.VERSION_NAME} (https://github.com/ammargsuhairi/AudioCast)"
    private val KPOE_SERVERS = listOf(
        "https://lyricsplus.prjktla.my.id",
        "https://lyricsplus.binimum.org",
        "https://lyricsplus.prjktla.workers.dev",
    )
    private val UNISON_SERVERS = listOf("https://unison.betterlyrics.org", "https://unison.boidu.dev")

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "lyrics").apply { isDaemon = true } }

    private class Q(rawTitle: String, rawArtist: String, val album: String, val durMs: Long) {
        val artist: String = tidyArtist(rawArtist)
        val title: String = tidyTitle(rawTitle, artist)
        val cleanT = cleanTitle(title)
        val cleanA = firstArtist(artist)
        val sec: Long = if (durMs > 0) Math.round(durMs / 1000.0) else 0L
    }

    /** Cari lirik di thread latar. [done] dipanggil dengan null kalau tidak ketemu / gagal. */
    fun fetchAsync(
        title: String, artist: String, album: String, durMs: Long, provider: String,
        done: (Result?) -> Unit
    ) {
        pool.execute {
            val r = try { fetch(Q(title, artist, album, durMs), provider) } catch (_: Throwable) { null }
            try { done(r) } catch (_: Throwable) { }
        }
    }

    private fun fetch(q: Q, provider: String): Result? {
        if (provider != "auto" && PROVIDERS.containsKey(provider)) return runProvider(provider, q)
        // Mode otomatis: semua penyedia dicoba paralel, hasil diambil menurut urutan prioritas.
        val futures = PROVIDERS.keys.map { id -> pool.submit(Callable { runProvider(id, q) }) }
        val deadline = System.currentTimeMillis() + 16_000
        try {
            for (f in futures) {
                val left = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
                val r = try { f.get(left, TimeUnit.MILLISECONDS) } catch (_: Throwable) { null }
                if (r != null) return r
            }
        } finally { futures.forEach { it.cancel(true) } }
        return null
    }

    private fun runProvider(id: String, q: Q): Result? {
        val lines = try {
            when (id) {
                "lyricsplus" -> kpoe(q, "lyricsplus")
                "qq" -> kpoe(q, "qq")
                "lrcred" -> lrcred(q)
                "unison" -> unison(q)
                "lrclib" -> lrclib(q)
                "kugou" -> kugou(q)
                else -> null
            }
        } catch (_: Throwable) { null }
        if (lines.isNullOrEmpty() || lines.all { it.t == 0L }) return null
        return Result(lines, PROVIDERS[id] ?: id)
    }

    // ------------------------------------------------------------------ LRCLIB
    private fun lrclib(q: Q): List<Line>? {
        val base = "https://lrclib.net/api"
        runCatching { lrclibGet(base, q.title, q.artist, q.album, q.sec) }.getOrNull()?.let { return it }
        if (q.cleanT != q.title || q.cleanA != q.artist)
            runCatching { lrclibGet(base, q.cleanT, q.cleanA, "", q.sec) }.getOrNull()?.let { return it }
        runCatching { lrclibSearch(base, "track_name=${enc(q.cleanT)}&artist_name=${enc(q.cleanA)}", q.durMs) }.getOrNull()?.let { return it }
        return runCatching { lrclibSearch(base, "q=${enc("${q.cleanT} ${q.cleanA}")}", q.durMs) }.getOrNull()
    }

    private fun lrclibGet(base: String, t: String, a: String, al: String, sec: Long): List<Line>? {
        if (t.isBlank() || a.isBlank()) return null
        val sb = StringBuilder("track_name=${enc(t)}&artist_name=${enc(a)}")
        if (al.isNotBlank()) sb.append("&album_name=").append(enc(al))
        if (sec > 0) sb.append("&duration=").append(sec)
        val o = JSONObject(http("$base/get?$sb") ?: return null)
        return lrclibSynced(o)
    }

    private fun lrclibSearch(base: String, query: String, durMs: Long): List<Line>? {
        val arr = JSONArray(http("$base/search?$query") ?: return null)
        var best: JSONObject? = null
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("syncedLyrics").isBlank()) continue
            val diff = if (durMs > 0) abs(o.optDouble("duration", 0.0) * 1000 - durMs).toLong() else 0L
            if (diff < bestDiff) { bestDiff = diff; best = o }
        }
        if (best == null || (durMs > 0 && bestDiff > 10_000)) return null
        return lrclibSynced(best)
    }

    private fun lrclibSynced(o: JSONObject): List<Line>? {
        if (o.optBoolean("instrumental")) return null
        val lrc = o.optString("syncedLyrics")
        if (lrc.isBlank() || lrc == "null") return null
        return parseLrc(lrc).takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ KuGou
    private fun kugou(q: Q): List<Line>? {
        val kwTitle = q.title.replace(Regex("""\(.*?\)|（.*?）|「.*?」|『.*?』|<.*?>|《.*?》"""), "").trim().ifBlank { q.cleanT }
        val kwArtist = q.artist.replace(", ", "、").replace(" & ", "、").replace(".", "")
            .replace(Regex("""\(.*?\)"""), "").trim()
        val keyword = if (kwArtist.isBlank()) kwTitle else "$kwTitle - $kwArtist"
        val search = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${enc(keyword)}" +
            (if (q.sec > 0) "&duration=${q.sec * 1000}" else "")
        val cands = JSONObject(http(search) ?: return null).optJSONArray("candidates") ?: return null
        var bestId = 0L; var bestKey = ""; var bestDiff = Double.MAX_VALUE
        for (i in 0 until cands.length()) {
            val c = cands.optJSONObject(i) ?: continue
            val id = c.optLong("id", 0L); val key = c.optString("accesskey")
            if (id == 0L || key.isBlank()) continue
            val d = c.optLong("duration", 0L)
            val diff = if (q.sec > 0) minOf(abs(d - q.sec).toDouble(), abs(d - q.sec * 1000) / 1000.0) else 0.0
            if (diff < bestDiff) { bestDiff = diff; bestId = id; bestKey = key }
        }
        if (bestId == 0L || (q.sec > 0 && bestDiff > 8)) return null
        val dl = "https://lyrics.kugou.com/download?fmt=lrc&charset=utf8&client=pc&ver=1&id=$bestId&accesskey=${enc(bestKey)}"
        val content = JSONObject(http(dl) ?: return null).optString("content")
        if (content.isBlank()) return null
        val lrc = String(java.util.Base64.getDecoder().decode(content.trim()), Charsets.UTF_8)
        val credit = Regex("""^(?:作词|作曲|词|曲|编曲|制作人|词曲|填词|混音|录音|监制|Lyrics|Composer|Composed by|Written by|Arranger|Producer)\s*[:：]""", RegexOption.IGNORE_CASE)
        val stamp = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]""")
        val cleaned = lrc.lineSequence().filter { l ->
            !credit.containsMatchIn(l.replace(stamp, "").trim())
        }.joinToString("\n")
        return parseLrc(cleaned).takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ lrc.red (BiniLyrics) -> TTML
    private fun lrcred(q: Q): List<Line>? {
        for (query in listOf("${q.title} ${q.artist}".trim(), "${q.cleanT} ${q.cleanA}".trim()).distinct()) {
            val body = runCatching { http("https://lrc.red/api/v1?q=${enc(query)}") }.getOrNull() ?: continue
            val results = JSONObject(body).optJSONArray("results") ?: continue
            var best: JSONObject? = null
            var bestScore = Double.MAX_VALUE
            val target = norm(q.cleanT)
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                if (r.optString("lyricsUrl").isBlank()) continue
                val name = norm(r.optString("track_name"))
                var score = when {
                    name.isBlank() || name == target -> 0.0
                    name.contains(target) || target.contains(name) -> 1.0
                    else -> 5.0
                }
                var d = r.optDouble("duration", 0.0)
                if (d > 1000) d /= 1000.0
                if (q.sec > 0 && d > 0) score += minOf(abs(d - q.sec), 30.0) / 10.0
                if (score < bestScore) { bestScore = score; best = r }
            }
            if (best == null || bestScore >= 5.0) continue
            val ttml = http(best.optString("lyricsUrl")) ?: continue
            parseTtml(ttml)?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------------ LyricsPlus / QQ (server KPoe)
    private fun kpoe(q: Q, source: String): List<Line>? {
        val sb = StringBuilder("title=${enc(q.title)}&artist=${enc(q.artist)}")
        if (q.sec > 0) sb.append("&duration=").append(q.sec)
        if (q.album.isNotBlank()) sb.append("&album=").append(enc(q.album))
        sb.append("&source=").append(source)
        for (base in KPOE_SERVERS) {
            val body = runCatching { http("$base/v2/lyrics/get?$sb") }.getOrNull() ?: continue
            val lines = runCatching { parseKpoe(body) }.getOrNull()
            if (!lines.isNullOrEmpty()) return lines
        }
        return null
    }

    fun parseKpoe(body: String): List<Line>? {
        val arr = JSONObject(body).optJSONArray("lyrics") ?: return null
        val out = ArrayList<Line>()
        var firstAgent: String? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val t = item.optLong("time", 0L)
            val d = item.optLong("duration", 0L)
            val syl = item.optJSONArray("syllabus")
            var words: ArrayList<Word>? = null
            val sb = StringBuilder()
            var agent: String? = null
            if (syl != null && syl.length() > 0) {
                words = ArrayList()
                for (j in 0 until syl.length()) {
                    val s = syl.optJSONObject(j) ?: continue
                    if (s.optBoolean("isBackground")) continue
                    val text = s.optString("text")
                    val st = s.optLong("time", t)
                    val sd = s.optLong("duration", 0L)
                    words.add(Word(st, if (sd > 0) st + sd else st + 1, text))
                    sb.append(text)
                    if (agent == null) agent = s.optString("agent", "").ifBlank { s.optString("singer", "") }.ifBlank { null }
                }
            }
            val text = (if (sb.isNotBlank()) sb.toString() else item.optString("text")).trim()
            if (firstAgent == null && agent != null) firstAgent = agent
            val ag = if (agent != null && firstAgent != null && agent != firstAgent) 1 else 0
            val useWords = words?.takeIf { w -> w.any { x -> x.s.isNotBlank() } }
            out.add(Line(t, if (d > 0) t + d else 0L, text, ag, useWords))
        }
        return fixEnds(out).takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ Unison
    private fun unison(q: Q): List<Line>? {
        val sb = StringBuilder("song=${enc(q.title)}&artist=${enc(q.artist)}")
        if (q.album.isNotBlank()) sb.append("&album=").append(enc(q.album))
        if (q.sec > 0) sb.append("&duration=").append(q.sec)
        for (base in UNISON_SERVERS) {
            val body = runCatching { http("$base/lyrics?$sb") }.getOrNull() ?: continue
            val o = JSONObject(body)
            if (!o.optBoolean("success")) continue
            val data = o.optJSONObject("data") ?: continue
            val text = data.optString("lyrics")
            if (text.isBlank()) continue
            val lines = when (data.optString("format").lowercase()) {
                "ttml" -> parseTtml(text)
                "lrc" -> parseLrc(text).takeIf { it.isNotEmpty() }
                else -> null // teks polos tanpa waktu: tidak bisa disinkronkan
            }
            if (!lines.isNullOrEmpty()) return lines
        }
        return null
    }

    // ------------------------------------------------------------------ util
    private fun http(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 6000
            c.readTimeout = 9000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Lrclib-Client", UA)
            c.setRequestProperty("Accept", "application/json, text/plain, */*")
            if (c.responseCode != 200) null else c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}\s]"""), " ").replace(Regex("""\s+"""), " ").trim()

    // "Symphoni Yang Indah (Remastered 2026)" -> "Symphoni Yang Indah"
    private fun cleanTitle(t: String): String {
        var s = t.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "")
        s = s.replace(
            Regex("""\s+[-–]\s+(?=.*(remaster|version|live|mono|stereo|edit|deluxe|bonus|single|radio)).*$""", RegexOption.IGNORE_CASE), ""
        )
        return s.trim().ifBlank { t }
    }

    // Judul/artis dari video YouTube: "Geisha - Lumpuhkan Ingatanku (Official Video)" + kanal "Geisha Official"
    private fun tidyArtist(a: String): String =
        a.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*(VEVO|Official Channel|Official)$""", RegexOption.IGNORE_CASE), "").trim().ifBlank { a }

    private fun tidyTitle(t: String, artist: String): String {
        var s = t.replace(Regex("""\s*[(\[][^)\]]*(official|video|lyric|lirik|audio|mv|m/v|hd|4k|visualizer|klip)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\|.*$"""), "").trim()
        val i = s.indexOf(" - ")
        if (i > 0) {
            val left = norm(s.substring(0, i)); val a = norm(artist)
            if (left.isNotEmpty() && a.isNotEmpty() && (a.contains(left) || left.contains(a))) s = s.substring(i + 3).trim()
        }
        return s.ifBlank { t }
    }

    private fun firstArtist(a: String): String =
        a.split(Regex("""\s*(,|&|;|/|\sfeat\.?\s|\sft\.?\s|\sx\s)\s*""", RegexOption.IGNORE_CASE)).first().trim().ifBlank { a }

    /** Pastikan tiap baris punya waktu akhir: paling lambat sampai baris berikutnya mulai. */
    private fun fixEnds(lines: List<Line>): List<Line> {
        val sorted = lines.sortedBy { it.t }
        return sorted.mapIndexed { i, l ->
            val next = sorted.getOrNull(i + 1)?.t
            val end = when {
                l.e > l.t -> if (next != null && l.e > next) next else l.e
                next != null -> next
                else -> l.t + 5000
            }
            if (end == l.e) l else Line(l.t, end, l.s, l.agent, l.words)
        }
    }

    // ------------------------------------------------------------------ parser LRC
    private val tagAt by lazy { Regex("""^\s*\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]""") }
    private val offsetTag by lazy { Regex("""^\s*\[offset:\s*([+-]?\d+)\s*\]""", RegexOption.IGNORE_CASE) }
    private val wordTag by lazy { Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""") }

    fun parseLrc(lrc: String): List<Line> {
        var offset = 0L
        val out = ArrayList<Line>()
        for (raw in lrc.lineSequence()) {
            val om = offsetTag.find(raw)
            if (om != null) { offset = om.groupValues[1].toLong(); continue }
            val times = ArrayList<Long>()
            var rest = raw
            while (true) {
                val m = tagAt.find(rest) ?: break
                val frac = m.groupValues[3]
                val ms = when (frac.length) { 0 -> 0L; 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.toLong() }
                times.add(m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + ms)
                rest = rest.substring(m.range.last + 1)
            }
            if (times.isEmpty()) continue
            val text = wordTag.replace(rest, "").trim()
            times.forEach { out.add(Line((it - offset).coerceAtLeast(0), 0, text)) }
        }
        return fixEnds(out)
    }

    // ------------------------------------------------------------------ parser TTML (Apple / lrc.red / Unison)
    private val ttmlTok by lazy { Regex("""<(/?)([A-Za-z_][\w:.-]*)([^>]*?)(/?)>|([^<]+)""") }
    private val ttmlAttr by lazy { Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""") }

    private class Sp(val t: Long?, val e: Long?, val bg: Boolean)

    fun parseTtml(xml: String): List<Line>? {
        val out = ArrayList<Line>()
        val stack = ArrayList<Sp>()
        val agents = ArrayList<String>()
        var inP = false
        var pT: Long? = null
        var pE: Long? = null
        var pAgent = ""
        val words = ArrayList<Word>()
        val text = StringBuilder()

        fun finishP() {
            if (!inP) return
            inP = false
            val s = text.toString().replace(Regex("""\s+"""), " ").trim()
            val t = pT
            if (s.isNotEmpty() && t != null) {
                var idx = 0
                if (pAgent.isNotBlank()) {
                    if (agents.isEmpty()) agents.add(pAgent)
                    if (pAgent != agents[0]) idx = 1
                }
                val e = pE ?: words.lastOrNull()?.e ?: 0L
                val w = words.takeIf { list -> list.any { it.s.isNotBlank() } }
                out.add(Line(t, e, s, idx, w?.toList()))
            }
            words.clear(); text.setLength(0)
        }

        for (m in ttmlTok.findAll(xml)) {
            val txt = m.groups[5]?.value
            if (txt != null) {
                if (!inP || stack.any { it.bg }) continue
                val dec = decode(txt)
                if (dec.isBlank()) {
                    if (text.isNotEmpty() && !text.endsWith(" ")) text.append(' ')
                    if (words.isNotEmpty() && !words.last().s.endsWith(" ")) {
                        val w = words.removeAt(words.size - 1)
                        words.add(Word(w.t, w.e, w.s + " "))
                    }
                } else {
                    text.append(dec)
                    val sp = stack.lastOrNull { it.t != null }
                    if (sp != null) {
                        val st = sp.t!!
                        words.add(Word(st, sp.e ?: (st + 1), dec.replace(Regex("""\s*\n\s*"""), " ")))
                    }
                }
                continue
            }
            val closing = m.groupValues[1] == "/"
            val name = m.groupValues[2].substringAfterLast(':').lowercase()
            val selfClose = m.groupValues[4] == "/"
            if (closing) {
                if (name == "p") finishP()
                else if (name == "span" && stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                continue
            }
            val attrs = HashMap<String, String>()
            for (a in ttmlAttr.findAll(m.groupValues[3])) attrs[a.groupValues[1]] = a.groupValues[2].ifEmpty { a.groupValues[3] }
            when (name) {
                "p" -> {
                    finishP()
                    inP = true
                    pT = ttmlTime(attrs["begin"]); pE = ttmlTime(attrs["end"])
                    pAgent = attrs["ttm:agent"] ?: ""
                    if (selfClose) finishP()
                }
                "span" -> if (inP && !selfClose) {
                    val bg = attrs["ttm:role"] == "x-bg" || stack.any { it.bg }
                    stack.add(Sp(ttmlTime(attrs["begin"]), ttmlTime(attrs["end"]), bg))
                }
                "br" -> if (inP) text.append(' ')
            }
        }
        finishP()
        return fixEnds(out).takeIf { it.isNotEmpty() }
    }

    private fun ttmlTime(s: String?): Long? {
        if (s == null) return null
        val v = s.trim()
        return try {
            when {
                v.endsWith("ms") -> v.removeSuffix("ms").toDouble().toLong()
                v.endsWith("s") -> (v.removeSuffix("s").toDouble() * 1000).toLong()
                else -> {
                    val p = v.split(":")
                    when (p.size) {
                        1 -> (p[0].toDouble() * 1000).toLong()
                        2 -> ((p[0].toLong() * 60 + p[1].toDouble()) * 1000).toLong()
                        3 -> ((p[0].toLong() * 3600 + p[1].toLong() * 60 + p[2].toDouble()) * 1000).toLong()
                        else -> null
                    }
                }
            }
        } catch (_: Exception) { null }
    }

    private fun decode(s: String): String =
        s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&#x27;", "'")
}

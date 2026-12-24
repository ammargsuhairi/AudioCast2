package com.ghani.audiocast

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Menyimpan info lagu yang lagi diputar di Android, dikirim ke iPhone lewat WebSocket. */
object NowPlaying {
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var onLyrics: (() -> Unit)? = null
    @Volatile var onVideo: (() -> Unit)? = null
    private var pkg = ""
    private var ytId = ""
    private var videoOn = true
    private var ytGen = 0

    private var controller: MediaController? = null
    private var lyricsKey = ""
    private var lyricsState = "none" // none | loading | ok
    private var lyricsLines: List<Lyrics.Line>? = null
    private var lyricsSource = ""
    private var provider = "auto"
    private var fetchGen = 0

    private var active = false
    private var title = ""
    private var artist = ""
    private var album = ""
    private var app = ""
    private var dur = 0L
    private var pos = 0L
    private var posAt = 0L
    private var speed = 1f
    private var playing = false
    private var art: String? = null
    private var artKey = ""

    fun update(ctx: Context, c: MediaController?) {
        var lyricsChanged = false
        synchronized(this) {
            controller = c
            pkg = c?.packageName ?: ""
            val m = c?.metadata
            val s = c?.playbackState
            active = m != null
            if (m != null && c != null) {
                val prevTitle = title
                title = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
                artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
                album = m.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
                if (title.isNotBlank() && title != prevTitle) AppLog.add("Lagu: $title - $artist")
                dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
                app = try {
                    val pm = ctx.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString()
                } catch (e: Exception) { c.packageName }
                val bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                val key = "$title|$artist|$album|${bmp != null}"
                if (key != artKey) { artKey = key; art = bmp?.let { encode(it) } }
                lyricsChanged = trackChanged()
            } else if (lyricsKey.isNotEmpty()) {
                lyricsKey = ""; lyricsState = "none"; lyricsLines = null; fetchGen++; ytGen++; ytId = ""
                lyricsChanged = true
            }
            if (s != null) {
                playing = s.state == PlaybackState.STATE_PLAYING || s.state == PlaybackState.STATE_BUFFERING
                pos = s.position
                posAt = s.lastPositionUpdateTime
                speed = if (s.playbackSpeed > 0f) s.playbackSpeed else 1f
            } else playing = false
        }
        onChange?.invoke()
        if (lyricsChanged) try { onLyrics?.invoke() } catch (_: Throwable) { }
    }

    /** Dipanggil di dalam synchronized. True kalau lagu baru -> cari lirik. */
    private fun trackChanged(): Boolean {
        if (title.isBlank() || artist.isBlank()) {
            // Judul/artis belum lengkap (sebagian pemutar mengirim bertahap): jangan cari dulu, supaya tidak salah lagu
            if (lyricsKey.isEmpty()) return false
            lyricsKey = ""; lyricsState = "none"; lyricsLines = null; fetchGen++; ytGen++; ytId = ""
            return true
        }
        val k = "$title|$artist"
        if (k == lyricsKey) return false
        lyricsKey = k
        lyricsState = "loading"
        lyricsLines = null
        startFetch()
        startVideoFetch()
        return true
    }

    /** Dipanggil di dalam synchronized: cari lirik lagu sekarang memakai penyedia terpilih. */
    private fun startFetch() {
        lyricsState = "loading"
        lyricsLines = null
        lyricsSource = ""
        val gen = ++fetchGen
        val t = title; val a = artist; val al = album; val d = dur; val p = provider
        try {
            Lyrics.fetchAsync(t, a, al, d, p) { res ->
                var send = false
                synchronized(this) {
                    if (gen == fetchGen) {
                        lyricsLines = res?.lines
                        lyricsSource = res?.source ?: ""
                        lyricsState = if (res == null || res.lines.isEmpty()) "none" else "ok"
                        send = true
                    }
                }
                if (send) {
                    AppLog.add(if (res == null) "Lirik tidak ditemukan ($p)" else "Lirik dari ${res.source} (${res.lines.size} baris)")
                    try { onLyrics?.invoke() } catch (_: Throwable) { }
                }
            }
        } catch (_: Throwable) { lyricsState = "none" }
    }

    /** Dipanggil di dalam synchronized: cari video YouTube untuk lagu ini (hanya bila pemutarnya aplikasi YouTube). */
    private fun startVideoFetch() {
        ytId = ""
        val gen = ++ytGen
        if (!videoOn || !YouTube.isYouTubePackage(pkg)) return
        val t = title; val a = artist; val d = dur
        try {
            YouTube.findAsync(t, a, d) { id ->
                var send = false
                synchronized(this) { if (gen == ytGen) { ytId = id ?: ""; send = true } }
                if (send) {
                    AppLog.add(if (id != null) "Video YouTube ditemukan ($id)" else "Video YouTube tidak ditemukan")
                    try { onVideo?.invoke() } catch (_: Throwable) { }
                }
            }
        } catch (_: Throwable) { }
    }

    fun setVideoEnabled(on: Boolean) {
        var changed = false
        synchronized(this) {
            if (on == videoOn) return
            videoOn = on
            if (lyricsKey.isNotEmpty()) { startVideoFetch(); changed = true }
        }
        if (changed) try { onVideo?.invoke() } catch (_: Throwable) { }
    }

    @Synchronized
    fun videoMessage(): JSONObject = JSONObject().put("t", "yt").put("k", lyricsKey).put("id", ytId)

    /** Pilihan penyedia lirik dari iPhone: "auto" atau salah satu id di Lyrics.PROVIDERS. */
    fun setProvider(p: String) {
        var changed = false
        synchronized(this) {
            val np = if (p == "auto" || Lyrics.PROVIDERS.containsKey(p)) p else "auto"
            if (np != provider) {
                provider = np
                if (lyricsKey.isNotEmpty()) { startFetch(); changed = true }
            }
        }
        if (changed) try { onLyrics?.invoke() } catch (_: Throwable) { }
    }

    /** Kontrol dari iPhone: sebelumnya / berikutnya / putar-jeda lagu di Android. */
    fun control(action: String) {
        val tc = synchronized(this) { controller }?.transportControls ?: return
        val isPlaying = synchronized(this) { playing }
        when (action) {
            "prev" -> tc.skipToPrevious()
            "next" -> tc.skipToNext()
            "toggle" -> if (isPlaying) tc.pause() else tc.play()
        }
    }

    @Synchronized
    fun lyricsMessage(): JSONObject {
        val arr = JSONArray()
        lyricsLines?.forEach { l ->
            val row = JSONArray().put(l.t).put(l.s).put(l.e).put(l.agent)
            l.words?.let { ws ->
                val wa = JSONArray()
                ws.forEach { w -> wa.put(JSONArray().put(w.t).put(w.e).put(w.s)) }
                row.put(wa)
            }
            arr.put(row)
        }
        return JSONObject().put("t", "lyrics").put("k", lyricsKey).put("st", lyricsState)
            .put("src", lyricsSource).put("p", provider).put("lines", arr)
    }

    @Synchronized
    fun snapshot(): JSONObject {
        val now = SystemClock.elapsedRealtime()
        val p = if (playing) pos + ((now - posAt) * speed).toLong() else pos
        return JSONObject()
            .put("t", "meta")
            .put("active", active)
            .put("title", title)
            .put("artist", artist)
            .put("album", album)
            .put("app", app)
            .put("playing", playing)
            .put("dur", dur)
            .put("pos", p.coerceAtLeast(0))
            .put("art", art ?: JSONObject.NULL)
    }

    private fun encode(b: Bitmap): String {
        val sc = 360f / maxOf(b.width, b.height)
        val b2 = if (sc < 1f) Bitmap.createScaledBitmap(b, (b.width * sc).toInt(), (b.height * sc).toInt(), true) else b
        val out = ByteArrayOutputStream()
        b2.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}

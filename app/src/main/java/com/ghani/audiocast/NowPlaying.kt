package com.ghani.audiocast

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Menyimpan info lagu yang lagi diputar di Android, dikirim ke iPhone lewat WebSocket. */
object NowPlaying {
    @Volatile var onChange: (() -> Unit)? = null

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
        synchronized(this) {
            val m = c?.metadata
            val s = c?.playbackState
            active = m != null
            if (m != null && c != null) {
                title = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
                artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
                album = m.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
                dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
                app = try {
                    val pm = ctx.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString()
                } catch (e: Exception) { c.packageName }
                val bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                val key = "$title|$artist|$album|${bmp != null}"
                if (key != artKey) { artKey = key; art = try { bmp?.let { encode(it) } } catch (e: Exception) { null } }
            }
            if (s != null) {
                playing = s.state == PlaybackState.STATE_PLAYING || s.state == PlaybackState.STATE_BUFFERING
                pos = s.position
                posAt = s.lastPositionUpdateTime
                speed = if (s.playbackSpeed > 0f) s.playbackSpeed else 1f
            } else playing = false
        }
        try { onChange?.invoke() } catch (_: Exception) {}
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

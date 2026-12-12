package com.ghani.audiocast

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/** Dipakai cuma buat baca sesi media (judul, artis, sampul). Notifikasi lain tidak disentuh. */
class NowPlayingListener : NotificationListenerService() {
    private var msm: MediaSessionManager? = null
    private lateinit var cn: ComponentName
    private var cur: MediaController? = null

    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { NowPlaying.update(this@NowPlayingListener, cur) }
        override fun onPlaybackStateChanged(state: PlaybackState?) { refresh() }
        override fun onSessionDestroyed() { refresh() }
    }
    private val sessionsCb = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    override fun onListenerConnected() {
        cn = ComponentName(this, NowPlayingListener::class.java)
        msm = getSystemService(MediaSessionManager::class.java)
        try {
            msm?.addOnActiveSessionsChangedListener(sessionsCb, cn)
            refresh()
        } catch (_: SecurityException) {}
    }

    override fun onListenerDisconnected() {
        cur?.unregisterCallback(cb)
        try { msm?.removeOnActiveSessionsChangedListener(sessionsCb) } catch (_: Exception) {}
    }

    private fun refresh() {
        try { pick(msm?.getActiveSessions(cn)) } catch (_: SecurityException) {}
    }

    private fun pick(list: List<MediaController>?) {
        val next = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (next?.sessionToken != cur?.sessionToken) {
            cur?.unregisterCallback(cb)
            cur = next
            cur?.registerCallback(cb)
        }
        NowPlaying.update(this, cur)
    }
}

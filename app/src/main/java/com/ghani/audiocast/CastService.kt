package com.ghani.audiocast

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import org.json.JSONObject
import livekit.org.webrtc.AudioSource
import livekit.org.webrtc.AudioTrack
import livekit.org.webrtc.DataChannel
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpTransceiver
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import java.io.IOException
import java.nio.ByteBuffer

open class Sdp : SdpObserver {
    override fun onCreateSuccess(d: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(e: String?) {}
    override fun onSetFailure(e: String?) {}
}

class CastService : Service() {
    companion object {
        const val PORT = 8080
        const val ACTION_STOP = "stop"
        @Volatile var running = false
        @Volatile var clientConnected = false
        @Volatile var dropped = false
        @Volatile var clientName = ""
    }

    private var projection: MediaProjection? = null
    private var server: Server? = null
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var pc: PeerConnection? = null
    private var src: AudioSource? = null
    private var track: AudioTrack? = null
    @Volatile private var client: Client? = null
    private var rec: AudioRecord? = null
    private var scratch = ByteArray(0)
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        startForegroundNotif()
        val data = i?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(i.getIntExtra("code", 0), data).also {
            it.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, null)
        }
        initWebRtc()
        try {
            server = Server().also { it.start(0, false) }
        } catch (e: IOException) { stopSelf(); return START_NOT_STICKY }
        NowPlaying.onChange = { send(NowPlaying.snapshot()) }
        NowPlaying.onLyrics = { send(NowPlaying.lyricsMessage()) }
        NowPlaying.onVideo = { send(NowPlaying.videoMessage()) }
        AppLog.add("Siaran dimulai, server aktif di port $PORT")
        wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "audiocast").apply { acquire() }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audiocast:cast").apply { acquire() }
        running = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        clientConnected = false
        dropped = false
        AppLog.add("Siaran dihentikan")
        NowPlaying.onChange = null
        NowPlaying.onLyrics = null
        NowPlaying.onVideo = null
        try { sender.shutdown() } catch (_: Throwable) { }
        closePc()
        server?.stop()
        rec?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        factory?.dispose()
        adm?.release()
        projection?.stop()
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun startForegroundNotif() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("cast", "Audiocast", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, CastService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "cast")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Audiocast aktif")
            .setContentText("Audio Android disiarkan ke iPhone")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(0, "Berhenti", stop).build())
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    // ---------- WebRTC ----------

    private fun initWebRtc() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this).createInitializationOptions()
        )
        adm = JavaAudioDeviceModule.builder(this)
            .setUseStereoInput(true)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            // Buffer hasil rekam mic ditimpa dengan audio internal Android (AudioPlaybackCapture)
            .setAudioBufferCallback(JavaAudioDeviceModule.AudioBufferCallback { buf, _, ch, rate, bytes, ts ->
                fillFromPlayback(buf, ch, rate, bytes)
                ts
            })
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
        AppLog.add("Mesin WebRTC siap")
    }

    @SuppressLint("MissingPermission")
    private fun makeRecord(rate: Int, ch: Int): AudioRecord {
        val mask = if (ch == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate)
            .setChannelMask(mask)
            .build()
        val min = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(cfg)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(min * 2)
            .build()
        AppLog.add("Menangkap audio internal ($rate Hz, $ch kanal)")
        r.startRecording()
        return r
    }

    private fun fillFromPlayback(buf: ByteBuffer, ch: Int, rate: Int, bytes: Int) {
        val r = rec ?: makeRecord(rate, ch).also { rec = it }
        if (scratch.size < bytes) scratch = ByteArray(bytes)
        val n = maxOf(r.read(scratch, 0, bytes), 0)
        if (n < bytes) java.util.Arrays.fill(scratch, n, bytes, 0)
        buf.position(0)
        buf.put(scratch, 0, bytes)
    }

    private fun startPeer() {
        closePc()
        AppLog.add("Negosiasi WebRTC dimulai")
        val f = factory ?: return
        val cfg = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val p = f.createPeerConnection(cfg, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) { AppLog.add("ICE: $s") }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate) {
                send(JSONObject().put("t", "ice").put("c", JSONObject()
                    .put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex)))
            }
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }) ?: return
        val cons = MediaConstraints().apply {
            listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter")
                .forEach { mandatory.add(MediaConstraints.KeyValuePair(it, "false")) }
        }
        src = f.createAudioSource(cons)
        track = f.createAudioTrack("audio0", src)
        p.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        pc = p
        p.createOffer(object : Sdp() {
            override fun onCreateSuccess(d: SessionDescription) {
                p.setLocalDescription(Sdp(), d)
                send(JSONObject().put("t", "offer").put("sdp", d.description))
                AppLog.add("Offer dikirim ke iPhone")
            }
        }, MediaConstraints())
    }

    private fun closePc() {
        try {
            pc?.close()
            pc?.dispose()
            track?.dispose()
            src?.dispose()
        } catch (_: Exception) {}
        pc = null; track = null; src = null
    }

    private fun onSignal(m: JSONObject) {
        when (m.getString("t")) {
            "hello" -> startPeer()
            "answer" -> {
                pc?.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.ANSWER, m.getString("sdp")))
                AppLog.add("Answer dari iPhone diterima")
            }
            "ice" -> m.getJSONObject("c").let {
                pc?.addIceCandidate(IceCandidate(it.optString("sdpMid"), it.optInt("sdpMLineIndex"), it.getString("candidate")))
            }
            "bye" -> closePc()
            "ctl" -> NowPlaying.control(m.optString("a"))
            "cfg" -> {
                NowPlaying.setProvider(m.optString("p", "auto"))
                NowPlaying.setVideoEnabled(m.optBoolean("video", true))
                val n = m.optString("name", "").trim()
                if (n.isNotEmpty() && n != clientName) { clientName = n; AppLog.add("Perangkat: $n") }
            }
        }
    }

    // Kirim lewat thread latar (jaringan di thread utama = NetworkOnMainThreadException)
    private val sender = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun send(o: JSONObject) {
        val text = o.toString()
        try {
            sender.execute {
                try { client?.send(text) } catch (_: Throwable) { }
            }
        } catch (_: Throwable) { }
    }

    // ---------- HTTP + signaling ----------

    private inner class Server : NanoWSD(PORT) {
        override fun openWebSocket(h: IHTTPSession): WebSocket = Client(h)

        override fun serveHttp(s: IHTTPSession): Response =
            if (s.uri == "/" || s.uri == "/index.html")
                newChunkedResponse(Response.Status.OK, "text/html; charset=utf-8", assets.open("index.html"))
                    .also { it.addHeader("Cache-Control", "no-store") }
            else newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404")
    }

    private inner class Client(h: IHTTPSession) : WebSocket(h) {
        override fun onOpen() {
            client?.let { try { it.close(WebSocketFrame.CloseCode.NormalClosure, "baru", false) } catch (_: IOException) {} }
            client = this
            clientConnected = true
            dropped = false
            AppLog.add("iPhone terhubung")
            send(NowPlaying.snapshot())
            send(NowPlaying.lyricsMessage())
            send(NowPlaying.videoMessage())
            val owner = try { android.provider.Settings.Global.getString(contentResolver, "device_name") } catch (_: Exception) { null }
                ?: android.os.Build.MODEL
            send(JSONObject().put("t", "info").put("ver", BuildConfig.VERSION_NAME).put("owner", owner))
        }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, byRemote: Boolean) {
            if (client === this) {
                client = null
                closePc()
                clientConnected = false
                dropped = true
                AppLog.add("iPhone terputus")
            }
        }
        override fun onMessage(m: WebSocketFrame) {
            try { onSignal(JSONObject(m.textPayload)) } catch (_: Exception) {}
        }
        override fun onPong(p: WebSocketFrame?) {}
        override fun onException(e: IOException?) {}
    }
}

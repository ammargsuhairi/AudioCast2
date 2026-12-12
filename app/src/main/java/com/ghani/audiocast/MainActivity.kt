package com.ghani.audiocast

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private val ink = 0xFFF4F1EC.toInt()
    private val dim = 0xAAF4F1EC.toInt()
    private lateinit var access: TextView
    private lateinit var accessBtn: Button
    private lateinit var mainBtn: Button
    private lateinit var urlBox: TextView
    private lateinit var copyBtn: Button
    private val tick = object : Runnable { override fun run() { render(); h.postDelayed(this, 1000) } }

    override fun onCreate(b: Bundle?) { super.onCreate(b); setContentView(buildUi()) }
    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(t: String, sp: Float, c: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(c); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun btn(t: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f
        setTextColor(if (filled) 0xFF101827.toInt() else ink)
        setBackgroundColor(if (filled) ink else 0x22FFFFFF)
        setOnClickListener { onClick() }
    }

    private fun LinearLayout.add(v: View, top: Int = 0) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) })
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101827.toInt())
            setPadding(dp(24), dp(56), dp(24), dp(32))
        }
        root.add(label("Audiocast", 32f, ink, true))
        root.add(label("Siarkan audio Android ke Safari di iPhone lewat hotspot.", 15f, dim), 6)

        access = label("", 14f, dim)
        root.add(access, 36)
        accessBtn = btn("Buka pengaturan akses notifikasi", false) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        root.add(accessBtn, 10)

        mainBtn = btn("Mulai siarkan", true) { onMain() }
        root.add(mainBtn, 28)

        urlBox = label("", 17f, ink).apply { setTextIsSelectable(true) }
        root.add(urlBox, 24)
        copyBtn = btn("Salin alamat", false) {
            val u = localUrls().firstOrNull() ?: return@btn
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", u))
            Toast.makeText(this, "Alamat disalin", Toast.LENGTH_SHORT).show()
        }
        root.add(copyBtn, 10)
        return ScrollView(this).apply { setBackgroundColor(0xFF101827.toInt()); addView(root) }
    }

    private fun render() {
        val ok = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        access.text = if (ok) "Judul lagu bisa dibaca, jadi iPhone ikut menampilkan lagu yang sedang diputar."
        else "Aktifkan akses notifikasi untuk Audiocast supaya judul dan sampul lagu bisa tampil di iPhone."
        accessBtn.visibility = if (ok) View.GONE else View.VISIBLE

        val on = CastService.running
        mainBtn.text = if (on) "Berhenti siarkan" else "Mulai siarkan"
        val urls = localUrls()
        if (on && urls.isNotEmpty()) {
            urlBox.text = "Buka di Safari iPhone:\n" + urls.joinToString("\n")
            copyBtn.visibility = View.VISIBLE
        } else {
            urlBox.text = if (on) "Nyalakan hotspot, nanti alamatnya muncul di sini."
            else "Nyalakan hotspot Android dulu, lalu tekan Mulai siarkan. Android akan menanyakan izin rekam layar, tapi yang diambil hanya audio. Layar tidak disiarkan."
            urlBox.setTextColor(if (on) ink else dim)
            copyBtn.visibility = View.GONE
        }
        if (on && urls.isNotEmpty()) urlBox.setTextColor(ink)
    }

    private fun onMain() {
        if (CastService.running) {
            startService(Intent(this, CastService::class.java).setAction(CastService.ACTION_STOP))
            return
        }
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isEmpty()) askProjection() else requestPermissions(need.toTypedArray(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) askProjection()
        else Toast.makeText(this, "Izin mikrofon dibutuhkan oleh mesin WebRTC", Toast.LENGTH_LONG).show()
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 2)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        if (rc == 2 && res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, CastService::class.java).putExtra("code", res).putExtra("data", data))
        }
    }

    private fun localUrls(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name == "wlan1" }
            .flatMap { n ->
                n.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                    .map { "http://${it.hostAddress}:${CastService.PORT}" }
            }
    } catch (e: Exception) { emptyList() }
}

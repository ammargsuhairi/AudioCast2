@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.ghani.audiocast

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.net.NetworkInterface

/** Nama iPhone yang tampil di kartu perangkat. Ganti sesuai nama iPhone lu. */
private const val IPHONE_NAME = "iPhone AG"

private val Black = Color(0xFF000000)
private val CardFill = Color(0xFF0B0A0A)
private val White = Color(0xFFFFFFFF)
private val Green = Color(0xFF76CD26)
private val Red = Color(0xFFD72A3F)
private val LogDim = Color(0xFF9B9A9A)
private val Amber = Color(0xFFE0B341)

private val Inter = FontFamily(
    Font(R.font.inter, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.inter, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.inter, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

private data class Ui(
    val running: Boolean = false,
    val clientConnected: Boolean = false,
    val dropped: Boolean = false,
    val micOk: Boolean = false,
    val notifOk: Boolean = false,
    val listenerOk: Boolean = false,
    val urls: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val logVersion: Int = 0,
    val deviceName: String = ""
)

class MainActivity : ComponentActivity() {

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) {
            startForegroundService(
                Intent(this, CastService::class.java).putExtra("code", r.resultCode).putExtra("data", d)
            )
        }
    }
    private val reqLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        AppLog.installCrashCatcher(this)
        AppLog.add("AudioCast v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent { App() }
    }

    // ---------- logika ----------

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun deviceName(): String = try {
        Settings.Global.getString(contentResolver, "device_name")
    } catch (e: Exception) { null } ?: Build.MODEL

    private fun onMain(running: Boolean) {
        if (running) startService(Intent(this, CastService::class.java).setAction(CastService.ACTION_STOP))
        else projectionLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    private fun readUi() = Ui(
        running = CastService.running,
        clientConnected = CastService.clientConnected,
        dropped = CastService.dropped,
        micOk = granted(Manifest.permission.RECORD_AUDIO),
        notifOk = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS),
        listenerOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName),
        urls = localUrls(),
        logs = AppLog.snapshot(),
        logVersion = AppLog.version,
        deviceName = CastService.clientName
    )

    private fun localUrls(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name == "wlan1" }
            .flatMap { n ->
                n.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                    .map { "http://${it.hostAddress}:${CastService.PORT}" }
            }
    } catch (e: Exception) { emptyList() }

    // ---------- tampilan ----------

    @Composable
    private fun App() {
        var ui by remember { mutableStateOf(readUi()) }
        LaunchedEffect(Unit) { while (true) { ui = readUi(); delay(500) } }
        val name = remember { deviceName() }
        val ctx = LocalContext.current

        MaterialTheme(colorScheme = darkColorScheme(background = Black, surface = CardFill)) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Black)) {
                val u = maxWidth.value / 1080f
                if (!(ui.micOk && ui.notifOk && ui.listenerOk)) {
                    Permission(
                        ui, u,
                        onMic = { reqLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onNotif = { if (Build.VERSION.SDK_INT >= 33) reqLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        onListener = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    )
                } else {
                    Home(ui, name, u, onMain = { onMain(ui.running) }, onCopy = { url ->
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("url", url))
                        Toast.makeText(ctx, "Alamat disalin", Toast.LENGTH_SHORT).show()
                    }, onCopyLog = { txt ->
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("log", txt))
                        Toast.makeText(ctx, "Log disalin", Toast.LENGTH_SHORT).show()
                    })
                }
            }
        }
    }
}

// Semua ukuran mengikuti desain 1080 px lebar: 1 px desain = u dp.
private fun dpx(v: Float, u: Float): Dp = (v * u).dp

@Composable
private fun T(
    t: String, px: Float, u: Float, w: FontWeight, c: Color = White,
    modifier: Modifier = Modifier, align: TextAlign? = null
) = Text(
    t, modifier, color = c, fontSize = (px * u).coerceAtLeast(11.5f).sp, fontWeight = w,
    fontFamily = Inter, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis
)

@Composable
private fun GlassCard(
    modifier: Modifier, u: Float, fill: Color = CardFill,
    stroke: List<Color> = listOf(Color(0xFF3E3D3D), Color(0xFF151414)),
    onClick: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(dpx(76f, u))
    Box(
        modifier.clip(shape).background(fill)
            .border(BorderStroke(0.75.dp, Brush.linearGradient(stroke)), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content
    )
}

@Composable
private fun Logo(u: Float, modifier: Modifier = Modifier) =
    Image(
        painterResource(R.drawable.audiocast_logo), "Audiocast",
        modifier.width(dpx(315f, u)).aspectRatio(509f / 56f), contentScale = ContentScale.FillWidth
    )

@Composable
private fun Home(ui: Ui, name: String, u: Float, onMain: () -> Unit, onCopy: (String) -> Unit, onCopyLog: (String) -> Unit) {
    val cardMod = Modifier.padding(horizontal = dpx(79f, u)).fillMaxWidth().height(dpx(160f, u))
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Spacer(Modifier.height(dpx(137f, u)))
        Logo(u, Modifier.padding(start = dpx(72f, u)))
        Spacer(Modifier.height(dpx(65f, u)))
        T("Selamat datang, $name!", 46f, u, FontWeight.Bold, modifier = Modifier.padding(horizontal = dpx(68f, u)))
        Spacer(Modifier.height(dpx(105f, u)))

        val (status, statusColor) = when {
            ui.clientConnected -> "Terhubung" to Green
            ui.running && ui.dropped -> "Disconnected" to Red
            else -> "Tidak terhubung" to White
        }
        GlassCard(cardMod, u) {
            Row(Modifier.fillMaxSize().padding(start = dpx(82f, u), end = dpx(62f, u)), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_apple), null, Modifier.size(dpx(38f, u), dpx(45f, u)))
                Spacer(Modifier.width(dpx(53f, u)))
                T(ui.deviceName.ifBlank { IPHONE_NAME }, 32f, u, FontWeight.Normal)
                Spacer(Modifier.weight(1f))
                T(status, 32f, u, FontWeight.Normal, statusColor)
            }
        }

        Spacer(Modifier.height(dpx(60f, u)))

        when {
            ui.clientConnected -> GlassCard(cardMod, u, Color(0xFF10330B), listOf(Color(0xFF2C6A20), Color(0xFF10330B)), onMain) {
                T("Tersambung", 32f, u, FontWeight.Normal, modifier = Modifier.align(Alignment.Center))
            }
            ui.running -> GlassCard(cardMod, u, onClick = onMain) {
                T("Menunggu iPhone", 32f, u, FontWeight.Normal, modifier = Modifier.align(Alignment.Center))
            }
            else -> GlassCard(cardMod, u, onClick = onMain) {
                T("Hubungkan", 32f, u, FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            }
        }

        Box(Modifier.fillMaxWidth().height(dpx(421f, u)).padding(start = dpx(68f, u), end = dpx(40f, u), top = dpx(108f, u))) {
            if (ui.running) {
                Column {
                    T("IP Kamu:", 46f, u, FontWeight.Normal)
                    Spacer(Modifier.height(dpx(21f, u)))
                    val url = ui.urls.firstOrNull()
                    T(
                        url?.removePrefix("http://") ?: "Hotspot belum menyala", 46f, u, FontWeight.Bold,
                        modifier = if (url != null) Modifier.clickable { onCopy(url) } else Modifier
                    )
                }
            }
        }

        LogCard(ui.logs, ui.logVersion, u, onCopyLog, Modifier.padding(horizontal = dpx(64f, u)).fillMaxWidth().weight(1f).heightIn(min = dpx(420f, u)))
        Spacer(Modifier.height(dpx(80f, u)))
    }
}

@Composable
private fun LogCard(lines: List<String>, version: Int, u: Float, onCopy: (String) -> Unit, modifier: Modifier) {
    val state = rememberLazyListState()
    // Kunci pada version (bukan jumlah baris): log dibatasi 300 baris, jumlahnya berhenti naik tapi isinya terus bergeser.
    LaunchedEffect(version) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    GlassCard(modifier, u) {
        Column(Modifier.fillMaxSize().padding(start = dpx(48f, u), end = dpx(40f, u), top = dpx(48f, u), bottom = dpx(40f, u))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T("Log System", 32f, u, FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                T("Salin", 28f, u, FontWeight.Medium, Green, modifier = Modifier.clickable { onCopy(AppLog.dump()) }.padding(dpx(12f, u)))
                Spacer(Modifier.width(dpx(10f, u)))
                T("Bersihkan", 28f, u, FontWeight.Medium, Red, modifier = Modifier.clickable { AppLog.clear() }.padding(dpx(12f, u)))
            }
            Spacer(Modifier.height(dpx(16f, u)))
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state) {
                items(lines) { l ->
                    val lv = l.getOrNull(9) ?: 'I'
                    val color = when (lv) { 'E' -> Red; 'W' -> Amber; else -> LogDim }
                    val text = if (l.length > 11) l.substring(0, 8) + "  " + (if (lv != 'I') "$lv " else "") + l.substring(11) else l
                    Text(text, color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun Permission(ui: Ui, u: Float, onMic: () -> Unit, onNotif: () -> Unit, onListener: () -> Unit) {
    val cardMod = Modifier.padding(horizontal = dpx(79f, u)).fillMaxWidth().height(dpx(160f, u))
    Column(Modifier.fillMaxSize().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(dpx(278f, u)))
        Logo(u)
        Spacer(Modifier.height(dpx(23f, u)))
        T("Perizinan terlebih dahulu", 30f, u, FontWeight.Bold, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(dpx(150f, u)))

        PermRow("Rekam audio", ui.micOk, u, cardMod, onMic)
        Spacer(Modifier.height(dpx(48f, u)))
        PermRow("Notifikasi", ui.notifOk, u, cardMod, onNotif)
        Spacer(Modifier.height(dpx(48f, u)))
        PermRow("Baca lagu yang diputar", ui.listenerOk, u, cardMod, onListener)

        Spacer(Modifier.weight(1f))
        Text(
            "Izin rekam layar muncul saat menekan Hubungkan. Yang diambil hanya audio, layar tidak disiarkan.",
            color = LogDim, fontSize = 12.sp, fontFamily = Inter, textAlign = TextAlign.Center, lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = dpx(110f, u))
        )
        Spacer(Modifier.height(dpx(80f, u)))
    }
}

@Composable
private fun PermRow(label: String, ok: Boolean, u: Float, modifier: Modifier, onClick: () -> Unit) {
    GlassCard(modifier, u, onClick = if (ok) null else onClick) {
        Row(Modifier.fillMaxSize().padding(start = dpx(82f, u), end = dpx(62f, u)), verticalAlignment = Alignment.CenterVertically) {
            T(label, 32f, u, FontWeight.Normal, modifier = Modifier.weight(1f))
            T(if (ok) "Diizinkan" else "Izinkan", 32f, u, if (ok) FontWeight.Normal else FontWeight.Bold, if (ok) Green else White)
        }
    }
}

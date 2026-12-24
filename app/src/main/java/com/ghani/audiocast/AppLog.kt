package com.ghani.audiocast

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Catatan aktivitas untuk kartu "Log System".
 * Format baris: "HH:mm:ss L pesan" dengan L = I (info), W (peringatan), E (error).
 */
object AppLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    /** Naik tiap ada perubahan, dipakai UI untuk auto-scroll ke baris terbaru. */
    @Volatile var version = 0
        private set

    @Synchronized
    private fun put(level: Char, msg: String) {
        lines.addLast("${fmt.format(Date())} $level $msg")
        while (lines.size > 300) lines.removeFirst()
        version++
    }

    fun add(msg: String) = put('I', msg)
    fun warn(msg: String) = put('W', msg)
    fun err(msg: String) = put('E', msg)

    @Synchronized fun snapshot(): List<String> = lines.toList()
    @Synchronized fun dump(): String = lines.joinToString("\n")
    @Synchronized fun clear() { lines.clear(); version++ }

    /** Simpan penyebab crash ke file, lalu tampilkan di log app saat dibuka lagi (tanpa perlu adb). */
    fun installCrashCatcher(ctx: android.content.Context) {
        val f = java.io.File(ctx.applicationContext.filesDir, "last_crash.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                f.writeText("thread=${t.name}\n" + sw.toString().lines().take(30).joinToString("\n"))
            } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
        try {
            if (f.exists()) {
                err("=== APP CRASH SEBELUMNYA ===")
                f.readLines().forEach { err(it.trim()) }
                err("=== AKHIR CRASH ===")
                f.delete()
            }
        } catch (_: Throwable) { }
    }
}

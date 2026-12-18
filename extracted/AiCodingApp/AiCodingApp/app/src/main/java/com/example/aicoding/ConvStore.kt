package com.example.aicoding

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Penyimpanan riwayat tingkat proses. Dipakai bersama oleh semua instance Activity dan thread
 * permintaan, sehingga jawaban AI tetap tersimpan walau Activity sudah ditutup.
 * running dan errors hanya disentuh dari main thread.
 */
object ConvStore {
    val lock = Any()
    val list = mutableListOf<JSONObject>()
    val mainHandler = Handler(Looper.getMainLooper())

    // id percakapan -> pratinjau jawaban terakhir (sedang dikerjakan AI)
    val running = HashMap<String, CharSequence>()
    val errors = HashMap<String, String>()

    @Volatile var currentId: String? = null
    @Volatile var appVisible = false
    var onChanged: (() -> Unit)? = null
    var onProgress: ((String, CharSequence) -> Unit)? = null

    private var loaded = false
    private val saveExecutor = Executors.newSingleThreadExecutor()

    fun ensureLoaded(ctx: Context) {
        val app = ctx.applicationContext
        val file = File(app.filesDir, "conversations.json")
        var migrate = false
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val raw = if (file.exists()) {
                try { file.readText(Charsets.UTF_8) } catch (e: Exception) { "[]" }
            } else {
                migrate = true
                app.getSharedPreferences("app", Context.MODE_PRIVATE).getString("conversations", "[]") ?: "[]"
            }
            list.clear()
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
            } catch (e: Exception) {
                list.clear()
                migrate = false
                if (file.exists()) file.copyTo(File(app.filesDir, "conversations.json.bad"), overwrite = true)
            }
        }
        if (migrate && list.isNotEmpty()) save(app)
    }

    // Serialisasi dan penulisan di thread latar; mutasi data memakai lock
    fun save(ctx: Context) {
        val app = ctx.applicationContext
        saveExecutor.execute {
            try {
                val json = synchronized(lock) { JSONArray(list).toString() }
                val file = File(app.filesDir, "conversations.json")
                val tmp = File(app.filesDir, "conversations.json.tmp")
                tmp.writeText(json, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json, Charsets.UTF_8)
                    tmp.delete()
                }
                val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
                if (prefs.contains("conversations")) prefs.edit().remove("conversations").apply()
            } catch (e: Exception) {
                // gagal simpan: data di memori tetap utuh, coba lagi pada simpanan berikutnya
            }
        }
    }

    // Dipanggil di main thread setelah jawaban selesai atau gagal
    fun finishRequest(ctx: Context, convId: String, title: String, ok: Boolean) {
        running.remove(convId)
        if (running.isEmpty()) ctx.stopService(Intent(ctx, KeepAliveService::class.java))
        onChanged?.invoke()
        if (!appVisible) Notifier.done(ctx, title, ok)
    }
}

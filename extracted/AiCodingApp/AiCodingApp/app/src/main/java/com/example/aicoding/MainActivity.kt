package com.example.aicoding

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    companion object {
        private const val DEFAULT_BASE_URL = "https://api.anthropic.com"
        private const val DEFAULT_MODEL = "claude-haiku-5-5"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val NAV_LABELS = listOf("Chat", "Proyek", "Kode", "Profil")
    }

    private val prefs by lazy { getSharedPreferences("app", Context.MODE_PRIVATE) }
    private val workDir by lazy { File(filesDir, "project").apply { mkdirs() } }

    // Riwayat chat, hanya diakses dari UI thread
    private val history = JSONArray()

    private val panels = mutableListOf<View>()
    private val navButtons = mutableListOf<Button>()

    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout
    private lateinit var greetingView: View
    private lateinit var greetingTitle: TextView
    private lateinit var keyStatus: TextView
    private lateinit var prompt: EditText
    private lateinit var inputBar: LinearLayout
    private lateinit var navBar: LinearLayout
    private lateinit var fileListView: TextView
    private lateinit var topAvatar: ImageView
    private lateinit var profileAvatar: ImageView
    private lateinit var nameInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var modelInput: EditText

    private val pickAvatar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("avatar", it.toString()).apply()
            loadAvatar()
        }
    }

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            contentResolver.openInputStream(it)?.use { input -> unzip(input, workDir) }
            toast("ZIP berhasil diekstrak")
            refreshFiles()
        }
    }

    private val createZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        uri?.let {
            contentResolver.openOutputStream(it)?.use { out -> zipDirectory(workDir, out) }
            toast("ZIP berhasil disimpan")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        loadAvatar()
        showTab(0)
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }

        // Bar atas
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(makeText("AI Coding", 18f, true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        topAvatar = circleImage(44) { showTab(3) }
        top.addView(topAvatar, LinearLayout.LayoutParams(dp(44), dp(44)))
        column.addView(top, matchWrap())

        // Isi tab
        val content = FrameLayout(this)
        panels += buildChatPanel()
        panels += buildProjectPanel()
        panels += buildCodePanel()
        panels += buildProfilePanel()
        panels.forEach { content.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Kolom tanya (hanya di tab Chat)
        inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.glass_pill)
            setPadding(dp(8), dp(6), dp(6), dp(6))
            prompt = styledInput("Tanya Claude...").apply {
                background = null
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            addView(prompt, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(glassButton("↑") { sendMessage() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        }
        column.addView(inputBar, matchWrap(topDp = 8))

        // Navigasi bawah
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = getDrawable(R.drawable.glass_pill)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            NAV_LABELS.forEachIndexed { index, label ->
                val btn = Button(this@MainActivity).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    isAllCaps = false
                    textSize = 13f
                    background = null
                    setOnClickListener { showTab(index) }
                }
                navButtons.add(btn)
                addView(btn, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
        }
        column.addView(navBar, matchWrap(topDp = 8))

        root.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
        return root
    }

    private fun buildChatPanel(): View {
        chatList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(16))
        }
        greetingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(48), 0, dp(24))
            addView(makeText("✳", 40f, false))
            greetingTitle = makeText("", 24f, false).apply {
                typeface = Typeface.SERIF
                setPadding(0, dp(10), 0, dp(14))
            }
            addView(greetingTitle)
            keyStatus = makeText("", 13f, false, muted = true).apply {
                background = getDrawable(R.drawable.glass_pill)
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            addView(keyStatus)
        }
        chatList.addView(greetingView)
        chatScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(chatList)
        }
        return FrameLayout(this).apply { addView(chatScroll, FrameLayout.LayoutParams(MATCH, MATCH)) }
    }

    private fun buildProjectPanel(): View = page {
        addView(glassCard().apply {
            addView(makeText("Proyek", 20f, true))
            addView(makeText("Import ZIP untuk mengekstrak proyek, atau export folder kerja jadi ZIP.", 13f, false, muted = true))
            addView(glassButton("Import ZIP") { pickZip.launch(arrayOf("application/zip")) }, matchWrap(topDp = 14))
            addView(glassButton("Export ZIP") { createZip.launch("project.zip") }, matchWrap(topDp = 8))
        }, matchWrap())
    }

    private fun buildCodePanel(): View = page {
        addView(glassCard().apply {
            addView(makeText("File proyek", 20f, true))
            fileListView = makeText("", 13f, false, muted = true).apply {
                gravity = Gravity.START
                setPadding(0, dp(12), 0, 0)
            }
            addView(fileListView)
        }, matchWrap())
    }

    private fun buildProfilePanel(): View = page {
        addView(glassCard().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            profileAvatar = circleImage(112) { pickAvatar.launch(arrayOf("image/*")) }
            addView(profileAvatar, LinearLayout.LayoutParams(dp(112), dp(112)))
            addView(makeText("Ketuk foto untuk mengganti", 13f, false, muted = true).apply { setPadding(0, dp(8), 0, 0) })
        }, matchWrap(bottomDp = 12))

        addView(glassCard().apply {
            addView(makeText("Pengaturan API", 18f, true).apply { gravity = Gravity.START })
            nameInput = styledInput("Nama kamu")
            keyInput = styledInput("API key", password = true)
            urlInput = styledInput("Base URL (kosongkan untuk default)")
            modelInput = styledInput("Model (contoh: claude-haiku-5-5)")
            addView(nameInput, matchWrap(topDp = 12))
            addView(keyInput, matchWrap(topDp = 8))
            addView(urlInput, matchWrap(topDp = 8))
            addView(modelInput, matchWrap(topDp = 8))
            addView(glassButton("Simpan") { saveProfile() }, matchWrap(topDp = 12))
        }, matchWrap())
    }

    private fun page(build: LinearLayout.() -> Unit): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            build()
        }
        return ScrollView(this).apply { addView(col) }
    }

    private fun showTab(index: Int) {
        panels.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
        inputBar.visibility = if (index == 0) View.VISIBLE else View.GONE
        navButtons.forEachIndexed { i, b -> b.alpha = if (i == index) 1f else 0.45f }
        when (index) {
            0 -> updateGreeting()
            2 -> refreshFiles()
            3 -> loadProfile()
        }
    }

    private fun updateGreeting() {
        val name = prefs.getString("name", "").orEmpty().ifBlank { "Pengguna" }
        greetingTitle.text = "${greetingWord()}, $name"
        val hasKey = prefs.getString("api_key", "").orEmpty().isNotBlank()
        keyStatus.text = if (hasKey) "API siap digunakan" else "Atur API key di Profil"
    }

    private fun greetingWord(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour < 11 -> "Selamat pagi"
            hour < 15 -> "Selamat siang"
            hour < 18 -> "Selamat sore"
            else -> "Selamat malam"
        }
    }

    private fun addBubble(msg: String, fromUser: Boolean): TextView {
        val tv = makeText(msg, 15f, false).apply {
            gravity = Gravity.START
            background = getDrawable(R.drawable.glass_card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            setMargins(if (fromUser) dp(56) else 0, dp(6), if (fromUser) 0 else dp(56), dp(6))
        }
        chatList.addView(tv, lp)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    // ---------- Chat & API ----------

    private fun sendMessage() {
        val text = prompt.text.toString().trim()
        if (text.isEmpty()) return
        if (prefs.getString("api_key", "").isNullOrBlank()) {
            toast("Isi API key dulu di Profil")
            showTab(3)
            return
        }

        if (greetingView.parent != null) chatList.removeView(greetingView)
        prompt.setText("")
        addBubble(text, fromUser = true)
        history.put(JSONObject().put("role", "user").put("content", text))

        val snapshot = JSONArray(history.toString())
        val thinking = addBubble("Berpikir...", fromUser = false)

        Thread {
            try {
                val reply = callClaude(snapshot)
                runOnUiThread {
                    history.put(JSONObject().put("role", "assistant").put("content", reply))
                    thinking.text = reply
                }
            } catch (e: Exception) {
                runOnUiThread {
                    history.remove(history.length() - 1) // buang pesan user yang gagal
                    thinking.text = "Error: ${e.message}"
                }
            }
        }.start()
    }

    private fun callClaude(messages: JSONArray): String {
        val key = prefs.getString("api_key", "").orEmpty()
        val base = prefs.getString("base_url", DEFAULT_BASE_URL).orEmpty()
            .ifBlank { DEFAULT_BASE_URL }.trimEnd('/').removeSuffix("/v1")

        val conn = URL("$base/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 30_000
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")

            val body = JSONObject()
                .put("model", prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL })
                .put("max_tokens", 2048)
                .put("messages", messages)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw Exception("HTTP $code: ${raw.take(300)}")

            val blocks = JSONObject(raw).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until blocks.length()) {
                val block = blocks.getJSONObject(i)
                if (block.optString("type") == "text") sb.append(block.getString("text"))
            }
            return sb.toString().ifBlank { "(jawaban kosong)" }
        } finally {
            conn.disconnect()
        }
    }

    // ---------- Profil ----------

    private fun loadProfile() {
        nameInput.setText(prefs.getString("name", ""))
        keyInput.setText(prefs.getString("api_key", ""))
        urlInput.setText(prefs.getString("base_url", ""))
        modelInput.setText(prefs.getString("model", DEFAULT_MODEL))
    }

    private fun saveProfile() {
        prefs.edit()
            .putString("name", nameInput.text.toString().trim())
            .putString("api_key", keyInput.text.toString().trim())
            .putString("base_url", urlInput.text.toString().trim().ifBlank { DEFAULT_BASE_URL })
            .putString("model", modelInput.text.toString().trim().ifBlank { DEFAULT_MODEL })
            .apply()
        toast("Pengaturan tersimpan")
    }

    private fun loadAvatar() {
        val saved = prefs.getString("avatar", null)
        if (saved == null) {
            topAvatar.setImageResource(R.drawable.default_avatar)
            profileAvatar.setImageResource(R.drawable.default_avatar)
            return
        }
        try {
            val uri = Uri.parse(saved)
            topAvatar.setImageURI(uri)
            profileAvatar.setImageURI(uri)
        } catch (e: Exception) {
            toast("Foto tidak bisa dibuka")
        }
    }

    // ---------- Kode & ZIP ----------

    private fun refreshFiles() {
        if (!::fileListView.isInitialized) return
        fileListView.text = workDir.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(workDir).path }
            .sorted()
            .joinToString("\n")
            .ifBlank { "Belum ada file. Import ZIP dulu." }
    }

    private fun unzip(input: InputStream, dest: File) {
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val file = File(dest, entry.name).canonicalFile
                if (file.path.startsWith(dest.canonicalPath)) {
                    if (entry.isDirectory) {
                        file.mkdirs()
                    } else {
                        file.parentFile?.mkdirs()
                        file.outputStream().use { zis.copyTo(it) }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun zipDirectory(src: File, out: OutputStream) {
        ZipOutputStream(out).use { zos ->
            src.walkTopDown().filter { it.isFile }.forEach { file ->
                zos.putNextEntry(ZipEntry(file.relativeTo(src).path))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    // ---------- Helper ----------

    private fun makeText(value: String, size: Float, bold: Boolean, muted: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(if (muted) Color.parseColor("#B3FFFFFF") else Color.WHITE)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun glassCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.glass_card)
        setPadding(dp(18), dp(18), dp(18), dp(18))
    }

    private fun glassButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = getDrawable(R.drawable.glass_button)
        setOnClickListener { onClick() }
    }

    private fun styledInput(hint: String, password: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Color.parseColor("#80FFFFFF"))
        setTextColor(Color.WHITE)
        background = getDrawable(R.drawable.glass_input)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        }
    }

    private fun circleImage(sizeDp: Int, onClick: () -> Unit) = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = getDrawable(R.drawable.glass_circle)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setOval(0, 0, v.width, v.height)
            }
        }
        clipToOutline = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun matchWrap(topDp: Int = 0, bottomDp: Int = 0) =
        LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(topDp), 0, dp(bottomDp)) }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

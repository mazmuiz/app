package com.example.aicoding

import android.Manifest
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.core.widget.doOnTextChanged
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.widget.PopupWindow
import android.widget.Toast
import java.io.ByteArrayOutputStream
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.text.Spanned
import android.text.SpannableStringBuilder
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.Base64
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private data class Attachment(
    val name: String,
    val kind: String,          // "text", "image", "zip", "file"
    val text: String? = null,
    val mime: String? = null,
    val base64: String? = null
)

class MainActivity : AppCompatActivity() {

    companion object {
        private const val DEFAULT_BASE_URL = "https://api.anthropic.com"
        private const val DEFAULT_MODEL = "claude-haiku-5-5"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val MAX_TOKENS = 8192
        // Jeda minimal antar update layar saat streaming
        private const val STREAM_UI_INTERVAL_MS = 80L
        // Jumlah pesan terakhir yang dikirim utuh; pesan lebih lama diringkas
        private const val FULL_CONTEXT_TAIL = 3
        private val SYSTEM_PROMPT = """
Kamu adalah asisten coding di aplikasi Android. Pengguna bisa meminta kode, proyek, atau ZIP.
Aplikasi yang menampilkan jawabanmu akan mengemasnya menjadi ZIP, jadi JANGAN bilang kamu tidak bisa membuat ZIP.
Untuk setiap file, tulis dengan format persis seperti ini:
```file:path/relatif/nama.ext
(isi lengkap file)
```
Gunakan path relatif tanpa tanda / di depan dan tanpa "..".
Pakai blok file HANYA untuk file yang benar-benar kamu serahkan. Jangan menulis blok file untuk contoh, penjelasan format, atau saat meminta data tambahan; jelaskan dengan kalimat biasa.
Gunakan format sederhana: hindari heading dengan tanda # dan tabel; pakai kalimat biasa dan bullet dengan tanda -.
Untuk proyek Android, selalu sertakan settings.gradle.kts dengan rootProject.name berisi nama proyek, dan app_name di strings.xml.
Tulis isi file lengkap, jangan dipotong. Jika permintaannya terlalu besar untuk satu jawaban, bagi per bagian sesuai permintaan pengguna.
Di luar blok file, tulis penjelasan singkat dalam bahasa Indonesia.
Pada riwayat lama, isi file atau lampiran bisa sudah dihilangkan dan diganti catatan singkat. Jika isinya dibutuhkan, minta pengguna melampirkannya lagi atau tulis ulang dengan format file di atas; jangan meniru catatan ringkasan itu di jawabanmu.
""".trimIndent()
        private val NAV_LABELS = listOf("Chat", "Riwayat", "File", "Profil")
        private val TEXT_EXT = setOf(
            "txt", "md", "kt", "java", "xml", "json", "gradle", "kts", "py", "js", "ts",
            "html", "css", "yml", "yaml", "csv", "sh", "c", "cpp", "h", "go", "rs", "sql",
            "properties", "toml", "ini", "cfg", "conf", "log", "bat", "cmake", "mk", "hpp", "cc", "cs",
            "php", "rb", "swift", "dart", "lua", "smali", "pro", "gitignore", "env", "tsx", "jsx", "vue", "kts"
        )
    }

    private val prefs by lazy { getSharedPreferences("app", Context.MODE_PRIVATE) }
    private val workDir by lazy { File(filesDir, "project").apply { mkdirs() } }
    private val convLock get() = ConvStore.lock
    private val conversations: MutableList<JSONObject> get() = ConvStore.list
    private var current: JSONObject? = null
        set(value) {
            field = value
            ConvStore.currentId = value?.optString("id")
        }
    private var liveBubble: TextView? = null
    private val storeChanged: () -> Unit = { onStoreChanged() }
    private val storeProgress: (String, CharSequence) -> Unit = { id, text ->
        if (current?.optString("id") == id) liveBubble?.text = text
    }
    private val attachments = mutableListOf<Attachment>()
    private val panels = mutableListOf<View>()
    private val navRows = mutableListOf<LinearLayout>()

    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout
    private lateinit var greetingView: View
    private lateinit var greetingTitle: TextView
    private lateinit var keyStatus: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var historySearch: EditText
    private lateinit var fileListView: TextView
    private lateinit var prompt: EditText
    private lateinit var inputBar: LinearLayout
    private lateinit var attachHint: TextView
    private lateinit var navBar: LinearLayout
    private lateinit var topAvatar: ImageView
    private lateinit var profileAvatar: ImageView
    private lateinit var nameInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var modelInput: EditText

    // ---------- Launcher ----------

    private val pickAvatar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("avatar", it.toString()).apply()
            loadAvatar()
        }
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { addAttachment(it, asImage = true) }
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { addAttachment(it, asImage = false) }
    }

    private val pickZipAttach = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            if (displayName(it).endsWith(".zip", ignoreCase = true)) attachZip(it) else addAttachment(it, asImage = false)
        }
    }

    private class MenuItem(val label: String, val icon: Int, val action: () -> Unit)

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp: Bitmap? ->
        bmp?.let { addBitmap(it) }
    }

    private val speechLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) {
            prompt.setText(text)
            prompt.setSelection(text.length)
        }
    }

    private var pendingZip: List<Pair<String, String>> = emptyList()

    private val createZipDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        uri?.let { writeZipFiles(it, pendingZip) }
    }

    private val importZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            contentResolver.openInputStream(it)?.use { input -> unzip(input, workDir) }
            toast("ZIP berhasil diekstrak")
            refreshFiles()
        }
    }

    private val exportZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        uri?.let {
            contentResolver.openOutputStream(it)?.use { out -> zipDirectory(workDir, out) }
            toast("ZIP berhasil disimpan")
        }
    }

    // ---------- Lifecycle ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadConversations()
        ConvStore.currentId?.let { id -> current = conversations.firstOrNull { it.optString("id") == id } }
        setContentView(buildUi())
        loadAvatar()
        ConvStore.onChanged = storeChanged
        ConvStore.onProgress = storeProgress
        showTab(0)
    }

    override fun onStart() {
        super.onStart()
        ConvStore.appVisible = true
        getSystemService(NotificationManager::class.java).cancel(Notifier.ID_DONE)
    }

    override fun onStop() {
        ConvStore.appVisible = false
        super.onStop()
    }

    override fun onDestroy() {
        if (ConvStore.onChanged === storeChanged) ConvStore.onChanged = null
        if (ConvStore.onProgress === storeProgress) ConvStore.onProgress = null
        super.onDestroy()
    }

    // Dipanggil saat jawaban selesai di latar belakang
    private fun onStoreChanged() {
        renderConversation()
        refreshHistory()
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { background = getDrawable(R.drawable.bg_gradient) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }

        // Bar atas
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(makeText("AI Coding", 20f, true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        top.addView(glassButton("Baru") { startNewChat() },
            LinearLayout.LayoutParams(dp(72), dp(44)).apply { setMargins(0, 0, dp(10), 0) })
        topAvatar = circleImage(44) { showTab(3) }
        top.addView(topAvatar, LinearLayout.LayoutParams(dp(44), dp(44)))
        column.addView(top, matchWrap())

        // Isi tab
        val content = FrameLayout(this)
        panels += buildChatPanel()
        panels += buildHistoryPanel()
        panels += buildFilePanel()
        panels += buildProfilePanel()
        panels.forEach { content.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
        column.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Hint lampiran
        attachHint = makeText("", 12f, false, muted = true).apply {
            background = getDrawable(R.drawable.glass_pill)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
            setOnClickListener { attachments.clear(); updateAttachHint() }
        }
        column.addView(attachHint, matchWrap(topDp = 8))

        // Kolom tanya
        inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            background = getDrawable(R.drawable.glass_pill)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(Button(this@MainActivity).apply {
                text = "+"
                setTextColor(getColor(R.color.ink))
                isAllCaps = false
                textSize = 20f
                background = getDrawable(R.drawable.circle_outline)
                stateListAnimator = null
                setOnClickListener { showAttachPopup(it) }
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
            prompt = styledInput("Tanya AI...").apply {
                background = null
                setPadding(dp(10), dp(8), dp(10), dp(8))
                // Multi-baris: teks turun ke bawah, tinggi tumbuh sampai 6 baris lalu bisa di-scroll
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setHorizontallyScrolling(false)
                isSingleLine = false
                maxLines = 6
                minHeight = dp(46)
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(prompt, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(iconButton(R.drawable.ic_mic) { startVoiceInput() },
                LinearLayout.LayoutParams(dp(46), dp(46)).apply { setMargins(0, 0, dp(4), 0) })
            addView(Button(this@MainActivity).apply {
                text = "↑"
                setTextColor(getColor(R.color.on_accent))
                isAllCaps = false
                background = getDrawable(R.drawable.send_button)
                stateListAnimator = null
                textSize = 22f
                setOnClickListener { sendMessage() }
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
        }
        column.addView(inputBar, matchWrap(topDp = 8))

        // Navigasi bawah
        val navIcons = listOf(R.drawable.ic_spark, R.drawable.ic_project, R.drawable.ic_file, R.drawable.default_avatar)
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = getDrawable(R.drawable.glass_pill)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            NAV_LABELS.forEachIndexed { index, label ->
                val icon = ImageView(this@MainActivity).apply {
                    setImageResource(navIcons[index])
                }
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
                }
                row.tag = icon
                row.setOnClickListener { showTab(index) }
                row.background = getDrawable(if (index == 0) R.drawable.nav_pill_active else android.R.color.transparent)
                navRows.add(row)
                addView(row, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
        }
        column.addView(navBar, matchWrap(topDp = 4))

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
            addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_spark) },
                LinearLayout.LayoutParams(dp(56), dp(56)))
            greetingTitle = makeText("", 24f, false).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                setPadding(0, dp(10), 0, dp(14))
            }
            addView(greetingTitle)
            keyStatus = makeText("", 13f, false, muted = true).apply {
                background = getDrawable(R.drawable.glass_pill)
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            addView(keyStatus)
        }
        chatScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(chatList)
        }
        return FrameLayout(this).apply { addView(chatScroll, FrameLayout.LayoutParams(MATCH, MATCH)) }
    }

    private fun buildHistoryPanel(): View {
        historySearch = styledInput("Cari riwayat...")
        historyList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        historySearch.doOnTextChanged { _, _, _, _ -> refreshHistory() }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            addView(historySearch, matchWrap(bottomDp = 12))
            addView(historyList)
        }
        return ScrollView(this).apply { addView(col) }
    }

    private fun buildFilePanel(): View = page {
        addView(glassCard().apply {
            addView(makeText("File proyek", 20f, true))
            addView(makeText("Import ZIP untuk mengekstrak proyek, atau export folder kerja menjadi ZIP.", 13f, false, muted = true))
            addView(glassButton("Import ZIP") { importZip.launch(arrayOf("application/zip")) }, matchWrap(topDp = 14))
            addView(glassButton("Export ZIP") { exportZip.launch("project.zip") }, matchWrap(topDp = 8))
            fileListView = makeText("", 13f, false, muted = true).apply {
                gravity = Gravity.START
                setPadding(0, dp(14), 0, 0)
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
        attachHint.visibility = if (index == 0 && attachments.isNotEmpty()) View.VISIBLE else View.GONE
        navRows.forEachIndexed { i, row ->
            row.background = getDrawable(if (i == index) R.drawable.nav_pill_active else android.R.color.transparent)
            (row.tag as? ImageView)?.alpha = if (i == index) 1f else 0.55f
        }
        when (index) {
            0 -> { updateGreeting(); renderConversation() }
            1 -> refreshHistory()
            2 -> refreshFiles()
            3 -> loadProfile()
        }
    }

    private fun updateGreeting() {
        val name = prefs.getString("name", "").orEmpty().ifBlank { "Pengguna" }
        greetingTitle.text = "${greetingWord()}, $name"
        val hasKey = prefs.getString("api_key", "").orEmpty().isNotBlank()
        val model = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        keyStatus.text = if (hasKey) "$model  \u25BE" else "Atur API key di Profil"
        keyStatus.setOnClickListener { if (hasKey) showModelPicker() else showTab(3) }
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

    private fun renderConversation() {
        chatList.removeAllViews()
        chatList.addView(greetingView)
        val msgs = current?.optJSONArray("messages") ?: JSONArray()
        greetingView.visibility = if (msgs.length() == 0) View.VISIBLE else View.GONE

        // Kumpulkan file dari semua balasan (versi terbaru menang) untuk tombol "Download semua"
        val allFiles = LinkedHashMap<String, String>()
        var lastWithFiles = -1
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            if (m.optString("role") == "user") continue
            val fs = parseFiles(m.optString("content"))
            if (fs.isNotEmpty()) {
                fs.forEach { allFiles[it.first] = it.second }
                lastWithFiles = i
            }
        }

        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            val isUser = m.optString("role") == "user"
            val raw = m.optString("shown", m.optString("content"))
            addBubble(if (isUser) raw else stripFileBlocks(raw), isUser)
            if (!isUser) addZipButtons(m.optString("content"), if (i == lastWithFiles) allFiles.toList() else null)
        }

        // Jawaban yang sedang dikerjakan AI (tetap tampil walau Activity dibuat ulang)
        liveBubble = null
        val id = current?.optString("id")
        if (id != null) {
            ConvStore.errors[id]?.let { addBubble("Error: $it", false) }
            if (ConvStore.running.containsKey(id)) {
                liveBubble = addBubble("Berpikir...", false).also { b ->
                    ConvStore.running[id]?.let { b.text = it }
                }
            }
        }
    }

    private fun addBubble(msg: String, fromUser: Boolean): TextView {
        val tv = makeText(msg, 15f, false).apply {
            gravity = Gravity.START
            background = if (fromUser) getDrawable(R.drawable.bubble_user) else null
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(dp(3).toFloat(), 1f)
            text = renderMarkdown(msg)
        }
        val bubbleWidth = (resources.displayMetrics.widthPixels * 0.80).toInt()
        val lp = LinearLayout.LayoutParams(if (fromUser) bubbleWidth else WRAP, WRAP).apply {
            width = if (fromUser) bubbleWidth else MATCH
            gravity = if (fromUser) Gravity.END else Gravity.START
            setMargins(if (fromUser) dp(56) else dp(6), dp(6), if (fromUser) 0 else dp(6), dp(6))
        }
        chatList.addView(tv, lp)
        tv.setOnLongClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("chat", tv.text))
            toast("Pesan disalin")
            true
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private val FILE_BLOCK = Regex("```file:([^\\n]+)\\n([\\s\\S]*?)```")

    private fun parseFiles(text: String): List<Pair<String, String>> =
        FILE_BLOCK.findAll(text)
            .map { it.groupValues[1].trim() to it.groupValues[2] }
            .filter { (path, _) -> path.isNotEmpty() && !path.startsWith("/") && !path.contains("..") && path != "path/relatif/nama.ext" }
            .toList()

    // Sembunyikan isi file dari bubble, tampilkan nama file saja
    private fun stripFileBlocks(text: String): String =
        FILE_BLOCK.replace(text) { "Berkas: ${it.groupValues[1].trim()}" }

    // Pratinjau saat streaming: isi file yang belum selesai ditulis disembunyikan
    private fun streamingPreview(text: String): String {
        val open = text.lastIndexOf("```file:")
        if (open >= 0) {
            val nl = text.indexOf('\n', open)
            val closed = if (nl < 0) -1 else text.indexOf("```", nl + 1)
            if (closed < 0) {
                val name = if (nl < 0) "" else text.substring(open + 8, nl).trim()
                return stripFileBlocks(text.substring(0, open)) + "Berkas: $name (sedang ditulis...)"
            }
        }
        return stripFileBlocks(text)
    }

    // Riwayat lama: isi file dibuang agar prompt tidak membengkak
    private fun compactReply(text: String): String =
        FILE_BLOCK.replace(text) { "(file ${it.groupValues[1].trim()} dibuat sebelumnya, isinya tidak disertakan lagi)" }

    private fun addZipButtons(reply: String, all: List<Pair<String, String>>?) {
        val files = parseFiles(reply)
        if (files.isEmpty()) return
        val lp = { LinearLayout.LayoutParams(WRAP, dp(44)).apply { setMargins(dp(4), dp(4), 0, dp(6)) } }
        chatList.addView(glassButton("Download ZIP (${files.size} file)") { downloadZip(files) }, lp())
        if (all != null && all.size > files.size) {
            chatList.addView(glassButton("Download semua bagian (${all.size} file)") { downloadZip(all) }, lp())
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun cleanName(n: String): String =
        n.trim().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(40)

    // Nama ZIP diambil dari proyeknya sendiri, bukan nama tetap
    private fun suggestZipName(files: List<Pair<String, String>>): String {
        files.firstOrNull { it.first.substringAfterLast('/').startsWith("settings.gradle") }?.let { f ->
            Regex("rootProject\\.name\\s*=\\s*[\"']([^\"']+)[\"']").find(f.second)?.groupValues?.get(1)
                ?.let { cleanName(it) }?.takeIf { it.isNotBlank() }?.let { return "$it.zip" }
        }
        files.firstOrNull { it.first.endsWith("res/values/strings.xml") }?.let { f ->
            Regex("<string\\s+name=\"app_name\"[^>]*>([^<]+)</string>").find(f.second)?.groupValues?.get(1)
                ?.let { cleanName(it) }?.takeIf { it.isNotBlank() }?.let { return "$it.zip" }
        }
        if (files.all { it.first.contains('/') }) {
            val roots = files.map { it.first.substringBefore('/') }.toSet()
            if (roots.size == 1) cleanName(roots.first()).takeIf { it.isNotBlank() }?.let { return "$it.zip" }
        }
        val title = cleanName(current?.optString("title").orEmpty())
        return if (title.isNotBlank() && title != "Chat-baru") "$title.zip" else "proyek.zip"
    }

    // Android 10+: langsung masuk folder Download. Di bawahnya: pilih lokasi simpan.
    private fun downloadZip(files: List<Pair<String, String>>) {
        val name = suggestZipName(files)
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    writeZipFiles(uri, files, name)
                    return
                }
            } catch (e: Exception) {
                // lanjut ke pemilih lokasi
            }
        }
        pendingZip = files
        createZipDoc.launch(name)
    }

    private fun writeZipFiles(uri: Uri, files: List<Pair<String, String>>, label: String = "") {
        try {
            val unique = LinkedHashMap<String, String>()
            files.forEach { unique[it.first] = it.second }
            contentResolver.openOutputStream(uri)?.use { out ->
                ZipOutputStream(out).use { zos ->
                    unique.forEach { (path, content) ->
                        zos.putNextEntry(ZipEntry(path))
                        zos.write(content.toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }
                }
            }
            toast(if (label.isNotBlank()) "Tersimpan di folder Download: $label" else "ZIP ${unique.size} file berhasil disimpan")
        } catch (e: Exception) {
            toast("Gagal menyimpan ZIP: ${e.message}")
        }
    }

    private fun iconButton(iconRes: Int, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(iconRes)
        background = null
        setPadding(dp(11), dp(11), dp(11), dp(11))
        setOnClickListener { onClick() }
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Bicara sekarang...")
        try {
            speechLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            toast("Layanan suara tidak tersedia di HP ini")
        }
    }

    private fun showModelPicker() {
        val options = arrayOf("claude-haiku-5-5 (gratis)", "claude-sonnet-5-5 (gratis)", "Model lain (atur di Profil)")
        AlertDialog.Builder(this)
            .setTitle("Pilih model")
            .setItems(options) { _, which ->
                if (which == 2) {
                    showTab(3)
                } else {
                    prefs.edit().putString("model", if (which == 0) "claude-haiku-5-5" else "claude-sonnet-5-5").apply()
                    updateGreeting()
                }
            }
            .show()
    }

    // Kirim permintaan dengan streaming: setiap potongan teks langsung dikirim ke onDelta
    private fun callClaudeStream(messages: JSONArray, onDelta: (String) -> Unit): String {
        val key = prefs.getString("api_key", "").orEmpty()
        val base = prefs.getString("base_url", DEFAULT_BASE_URL).orEmpty()
            .ifBlank { DEFAULT_BASE_URL }.trimEnd('/').removeSuffix("/v1")
        val model = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }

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
                .put("model", model)
                .put("max_tokens", MAX_TOKENS)
                .put("system", SYSTEM_PROMPT)
                .put("stream", true)
                .put("messages", messages)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw Exception("HTTP $code: ${err.take(300)}")
            }

            val sb = StringBuilder()
            conn.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val obj = JSONObject(data)
                    if (obj.optString("type") == "content_block_delta") {
                        val piece = obj.optJSONObject("delta")?.optString("text").orEmpty()
                        if (piece.isNotEmpty()) {
                            sb.append(piece)
                            onDelta(sb.toString())
                        }
                    }
                }
            }
            return sb.toString().ifBlank { "(jawaban kosong)" }
        } finally {
            conn.disconnect()
        }
    }

    // Ubah markdown sederhana menjadi teks rapi: **tebal**, `kode`, bullet, judul
    private val INLINE_MD = Regex("\\*\\*(.+?)\\*\\*|`([^`\\n]+)`")
    private val HEADING_MD = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET_MD = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val RULE_MD = Regex("^([-*_]\\s*){3,}$")

    // Tebal dan kode inline; sisa tanda ** yang tidak berpasangan dibuang
    private fun appendInline(sb: SpannableStringBuilder, text: String) {
        var last = 0
        for (m in INLINE_MD.findAll(text)) {
            sb.append(text.substring(last, m.range.first).replace("**", ""))
            val bold = m.groups[1]
            val start = sb.length
            if (bold != null) {
                sb.append(bold.value)
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                sb.append(m.groupValues[2])
                sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            last = m.range.last + 1
        }
        sb.append(text.substring(last).replace("**", ""))
    }

    // Markdown ringan: judul, tebal, kode, bullet. Tanda #, **, ``` dan --- tidak ditampilkan mentah.
    private fun renderMarkdown(src: String): CharSequence {
        val sb = SpannableStringBuilder()
        var inCode = false
        var prevBlank = true
        for (raw in src.replace("\r", "").lines()) {
            val line = raw.trimEnd()
            val t = line.trim()
            if (t.startsWith("```")) {
                inCode = !inCode
                continue
            }
            if (inCode) {
                val start = sb.length
                sb.append(line).append('\n')
                sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                prevBlank = false
                continue
            }
            if (t.isEmpty() || RULE_MD.matches(t)) {
                if (!prevBlank) sb.append('\n')
                prevBlank = true
                continue
            }
            val h = HEADING_MD.matchEntire(t)
            if (h != null) {
                val start = sb.length
                appendInline(sb, h.groupValues[2])
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(if (h.groupValues[1].length <= 2) 1.12f else 1.04f),
                    start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append('\n')
                prevBlank = false
                continue
            }
            val b = BULLET_MD.matchEntire(line)
            if (b != null) {
                val nested = b.groupValues[1].length >= 2
                sb.append(if (nested) "    ◦  " else "•  ")
                appendInline(sb, b.groupValues[2])
                sb.append('\n')
                prevBlank = false
                continue
            }
            appendInline(sb, if (t.startsWith("> ")) t.substring(2) else line)
            sb.append('\n')
            prevBlank = false
        }
        while (sb.isNotEmpty() && sb[sb.length - 1] == '\n') sb.delete(sb.length - 1, sb.length)
        return sb
    }

    // ---------- Riwayat ----------

    private fun refreshHistory() {
        historyList.removeAllViews()
        if (conversations.isEmpty()) {
            historyList.addView(makeText("Belum ada riwayat chat.", 14f, false, muted = true), matchWrap(topDp = 24))
            return
        }
        val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale("id"))
        val q = historySearch.text.toString().trim()
        conversations
            .filter { q.isEmpty() || it.optString("title").contains(q, ignoreCase = true) }
            .sortedByDescending { it.optLong("updated") }
            .forEach { conv ->
            val card = glassCard().apply {
                isClickable = true
                setOnClickListener { openConversation(conv) }
                addView(makeText(conv.optString("title"), 16f, true).apply { gravity = Gravity.START })
                addView(makeText(fmt.format(Date(conv.optLong("updated"))), 12f, false, muted = true).apply {
                    gravity = Gravity.START
                })
                addView(glassButton("Hapus") { deleteConversation(conv) }, matchWrap(topDp = 8))
            }
            historyList.addView(card, matchWrap(bottomDp = 10))
        }
    }

    private fun openConversation(conv: JSONObject) {
        current = conv
        attachments.clear()
        updateAttachHint()
        showTab(0)
    }

    private fun startNewChat() {
        current = null
        attachments.clear()
        updateAttachHint()
        showTab(0)
    }

    private fun deleteConversation(conv: JSONObject) {
        val id = conv.optString("id")
        synchronized(convLock) { conversations.removeAll { it.optString("id") == id } }
        if (current?.optString("id") == id) current = null
        saveConversations()
        refreshHistory()
    }

    private fun loadConversations() = ConvStore.ensureLoaded(applicationContext)

    private fun saveConversations() = ConvStore.save(applicationContext)

    private fun ensureCurrent(): JSONObject {
        current?.let { return it }
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("id", now.toString())
            .put("title", "Chat baru")
            .put("updated", now)
            .put("messages", JSONArray())
            .also { current = it }
    }

    // ---------- Lampiran ----------

    private fun showAttachPopup(anchor: View) {
        lateinit var popup: PopupWindow
        val items = listOf(
            MenuItem("Kamera", R.drawable.ic_camera) { cameraLauncher.launch(null) },
            MenuItem("Foto", R.drawable.ic_photo) { pickPhoto.launch("image/*") },
            MenuItem("File", R.drawable.ic_file) { pickFile.launch("*/*") },
            MenuItem("Proyek", R.drawable.ic_project) { pickFromProject() },
            MenuItem("", 0) {},
            MenuItem("Konektor", R.drawable.ic_connector) { toast("Konektor belum tersedia") },
            MenuItem("Lainnya", R.drawable.ic_more) { showMoreMenu() }
        )

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.glass_menu)
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        items.forEach { item ->
            if (item.label.isEmpty()) {
                menu.addView(View(this).apply { setBackgroundColor(getColor(R.color.border)) },
                    LinearLayout.LayoutParams(MATCH, dp(1)).apply { setMargins(dp(12), dp(8), dp(12), dp(8)) })
            } else {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    isClickable = true
                    addView(ImageView(this@MainActivity).apply { setImageResource(item.icon) },
                        LinearLayout.LayoutParams(dp(22), dp(22)))
                    addView(makeText(item.label, 16f, false).apply {
                        gravity = Gravity.START
                        setPadding(dp(14), 0, 0, 0)
                    }, LinearLayout.LayoutParams(WRAP, WRAP))
                    setOnClickListener {
                        popup.dismiss()
                        item.action()
                    }
                }
                menu.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }

        menu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup = PopupWindow(menu, dp(230), WRAP, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 0f
            isOutsideTouchable = true
        }
        // Tampilkan di atas tombol +
        popup.showAsDropDown(anchor, 0, -(anchor.height + menu.measuredHeight + dp(8)))
    }

    private fun showMoreMenu() {
        AlertDialog.Builder(this)
            .setTitle("Lainnya")
            .setItems(arrayOf("ZIP", "Hapus semua lampiran")) { _, which ->
                when (which) {
                    0 -> pickZipAttach.launch("*/*")
                    1 -> { attachments.clear(); updateAttachHint() }
                }
            }
            .show()
    }

    private fun pickFromProject() {
        val files = workDir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(workDir).path }.sorted().toList()
        if (files.isEmpty()) return toast("Folder proyek masih kosong. Import ZIP dulu.")
        AlertDialog.Builder(this)
            .setTitle("Pilih file proyek")
            .setItems(files.toTypedArray()) { _, which ->
                val f = File(workDir, files[which])
                if (isTextLike(f.name, null)) {
                    attachments += Attachment(f.name, "text", text = f.readText().take(60_000))
                } else {
                    attachments += Attachment(f.name, "file")
                }
                updateAttachHint()
            }
            .show()
    }

    private fun addBitmap(bmp: Bitmap) {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        attachments += Attachment(
            "kamera-${System.currentTimeMillis()}.jpg", "image", mime = "image/jpeg",
            base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        )
        updateAttachHint()
    }

    private fun addAttachment(uri: Uri, asImage: Boolean) {
        val name = displayName(uri)
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        if (!asImage && (name.endsWith(".zip", ignoreCase = true) || mime == "application/zip")) return attachZip(uri)
        val bytes = readBytes(uri) ?: return toast("Gagal membaca file")
        when {
            asImage || mime.startsWith("image/") -> {
                if (bytes.size > 5 * 1024 * 1024) return toast("Foto maksimal 5 MB")
                attachments += Attachment(name, "image", mime = mime,
                    base64 = Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            isTextLike(name, mime) -> {
                attachments += Attachment(name, "text", text = String(bytes, Charsets.UTF_8).take(60_000))
            }
            else -> {
                attachments += Attachment(name, "file")
                toast("File biner hanya dikirim namanya")
            }
        }
        updateAttachHint()
    }

    private fun attachZip(uri: Uri) {
        val name = displayName(uri)
        toast("Membaca ZIP...")
        Thread {
            try {
                val folder = File(workDir, name.removeSuffix(".zip").ifBlank { "zip" })
                folder.mkdirs()
                val opened = contentResolver.openInputStream(uri)?.use { unzip(it, folder); true } ?: false
                if (!opened) {
                    runOnUiThread { toast("Gagal membuka ZIP") }
                    return@Thread
                }
                val files = folder.walkTopDown().filter { it.isFile }.toList()
                val sb = StringBuilder("Isi ZIP $name (${files.size} file):\n")
                files.take(300).forEach { sb.append("- ").append(it.relativeTo(folder).path).append('\n') }
                if (files.size > 300) sb.append("... dan ${files.size - 300} file lainnya\n")
                var budget = 40_000
                for (f in files) {
                    if (budget <= 0) break
                    if (!isTextLike(f.name, null) || f.length() > 1_000_000) continue
                    val content = f.readText().take(budget)
                    budget -= content.length
                    sb.append("\n--- ").append(f.relativeTo(folder).path).append(" ---\n").append(content).append('\n')
                }
                runOnUiThread {
                    attachments += Attachment(name, "zip", text = sb.toString())
                    refreshFiles()
                    updateAttachHint()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Gagal membuka ZIP: ${e.message}") }
            }
        }.start()
    }

    private fun updateAttachHint() {
        attachHint.visibility = if (attachments.isEmpty()) View.GONE else View.VISIBLE
        attachHint.text = "Lampiran: " + attachments.joinToString(", ") { it.name } + "  (ketuk untuk hapus)"
    }

    private fun isTextLike(name: String, mime: String?): Boolean {
        if (mime?.startsWith("text/") == true) return true
        return name.substringAfterLast('.', "").lowercase() in TEXT_EXT
    }

    private fun readBytes(uri: Uri): ByteArray? =
        contentResolver.openInputStream(uri)?.use { it.readBytes() }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "file"
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun askNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("asked_notif", false)
        ) {
            prefs.edit().putBoolean("asked_notif", true).apply()
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun startKeepAlive() {
        try {
            startForegroundService(Intent(this, KeepAliveService::class.java))
        } catch (e: Exception) {
            // tanpa service permintaan tetap jalan selama proses hidup
        }
    }

    // ---------- Chat & API ----------

    private fun sendMessage() {
        val typed = prompt.text.toString().trim()
        if (typed.isEmpty() && attachments.isEmpty()) return
        if (prefs.getString("api_key", "").isNullOrBlank()) {
            toast("Isi API key dulu di Profil")
            showTab(3)
            return
        }

        val conv = ensureCurrent()
        val convId = conv.optString("id")
        if (ConvStore.running.containsKey(convId)) return toast("AI masih mengerjakan pesan sebelumnya")
        ConvStore.errors.remove(convId)
        askNotifPermission()
        val msgs = conv.getJSONArray("messages")
        val images = attachments.filter { it.kind == "image" }
        val textParts = attachments.filter { it.kind != "image" }

        // Teks yang dikirim ke model (termasuk isi file)
        val apiText = buildString {
            append(typed.ifBlank { "Tolong analisis lampiran berikut." })
            textParts.forEach { a ->
                append("\n\n[Lampiran: ${a.name}]\n")
                when (a.kind) {
                    "text" -> append("```\n${a.text}\n```")
                    "zip" -> append(a.text ?: "")
                    else -> append("(file biner, isi tidak dibaca)")
                }
            }
        }
        // Teks yang tampil di layar
        val shown = buildString {
            append(typed)
            if (attachments.isNotEmpty()) {
                if (typed.isNotEmpty()) append("\n")
                append("[Lampiran] ").append(attachments.joinToString(", ") { it.name })
            }
        }

        synchronized(convLock) {
            msgs.put(JSONObject().put("role", "user").put("content", apiText).put("shown", shown))
            conv.put("updated", System.currentTimeMillis())
            if (msgs.length() == 1) conv.put("title", shown.lines().first().take(40).ifBlank { "Chat baru" })
            if (conversations.none { it.optString("id") == conv.optString("id") }) conversations.add(0, conv)
        }
        saveConversations()

        // Snapshot untuk API
        val snapshot = JSONArray()
        // Kirim hanya 12 pesan terakhir supaya permintaan lebih ringan dan cepat
        var startIdx = maxOf(0, msgs.length() - 12)
        while (startIdx < msgs.length() && msgs.getJSONObject(startIdx).optString("role") != "user") startIdx++
        // Pesan lama diringkas (lampiran dan isi file dibuang); beberapa pesan terakhir dikirim utuh
        for (i in startIdx until msgs.length()) {
            val m = msgs.getJSONObject(i)
            val role = m.getString("role")
            val full = i >= msgs.length() - FULL_CONTEXT_TAIL
            val content = when {
                full -> m.getString("content")
                role == "user" -> m.optString("shown").ifBlank { m.getString("content") }
                else -> compactReply(m.getString("content"))
            }
            snapshot.put(JSONObject().put("role", role).put("content", content))
        }
        if (images.isNotEmpty()) {
            val blocks = JSONArray()
            images.forEach { img ->
                blocks.put(JSONObject()
                    .put("type", "image")
                    .put("source", JSONObject()
                        .put("type", "base64")
                        .put("media_type", img.mime ?: "image/jpeg")
                        .put("data", img.base64)))
            }
            blocks.put(JSONObject().put("type", "text").put("text", apiText))
            snapshot.getJSONObject(snapshot.length() - 1).put("content", blocks)
        }

        prompt.setText("")
        attachments.clear()
        updateAttachHint()
        ConvStore.running[convId] = "Berpikir..."
        startKeepAlive()
        renderConversation()

        // Thread ini tidak menyentuh View; hasilnya masuk ke ConvStore sehingga tetap tersimpan
        // walau aplikasi ditutup selama proses berjalan
        val app = applicationContext
        Thread {
            try {
                var lastUi = 0L
                val reply = callClaudeStream(snapshot) { partial ->
                    val now = SystemClock.uptimeMillis()
                    if (now - lastUi >= STREAM_UI_INTERVAL_MS) {
                        lastUi = now
                        val preview = renderMarkdown(streamingPreview(partial))
                        ConvStore.mainHandler.post {
                            if (ConvStore.running.containsKey(convId)) {
                                ConvStore.running[convId] = preview
                                ConvStore.onProgress?.invoke(convId, preview)
                            }
                        }
                    }
                }
                ConvStore.mainHandler.post {
                    synchronized(ConvStore.lock) {
                        msgs.put(JSONObject().put("role", "assistant").put("content", reply).put("shown", reply))
                        conv.put("updated", System.currentTimeMillis())
                    }
                    ConvStore.save(app)
                    ConvStore.finishRequest(app, convId, conv.optString("title"), true)
                }
            } catch (e: Exception) {
                ConvStore.mainHandler.post {
                    synchronized(ConvStore.lock) {
                        msgs.remove(msgs.length() - 1)
                        if (msgs.length() == 0) ConvStore.list.removeAll { it.optString("id") == convId }
                    }
                    ConvStore.errors[convId] = e.message ?: e.toString()
                    ConvStore.save(app)
                    ConvStore.finishRequest(app, convId, conv.optString("title"), false)
                }
            }
        }.start()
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

    // ---------- File & ZIP ----------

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
        val destPath = dest.canonicalPath + File.separator
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val file = File(dest, entry.name).canonicalFile
                if (file.path.startsWith(destPath)) {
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
        setTextColor(getColor(if (muted) R.color.muted else R.color.ink))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 0f, 1f, 0x33000000)
    }

    private fun glassCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.glass_card)
        setPadding(dp(18), dp(18), dp(18), dp(18))
    }

    private fun glassButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(getColor(R.color.on_accent))
        isAllCaps = false
        background = getDrawable(R.drawable.glass_button)
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(22), 0, dp(22), 0)
        setOnClickListener { onClick() }
    }

    private fun styledInput(hint: String, password: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(getColor(R.color.muted))
        setTextColor(getColor(R.color.ink))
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

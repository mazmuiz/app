package com.example.aicoding

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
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
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var output: TextView
    private lateinit var prompt: EditText
    private lateinit var avatar: ImageView
    private lateinit var nameView: TextView

    private val prefs by lazy { getSharedPreferences("profile", Context.MODE_PRIVATE) }
    private val workDir by lazy { File(filesDir, "project").apply { mkdirs() } }

    // Pilih foto profil dari galeri
    private val pickAvatar = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("avatar", it.toString()).apply()
            showAvatar(it)
        }
    }

    // Ambil file ZIP lalu ekstrak ke folder kerja
    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            contentResolver.openInputStream(it)?.use { input -> unzip(input, workDir) }
            log("ZIP berhasil diekstrak")
        }
    }

    // Simpan folder kerja sebagai ZIP
    private val createZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let {
            contentResolver.openOutputStream(it)?.use { out -> zipDirectory(workDir, out) }
            log("ZIP berhasil disimpan")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        prefs.getString("avatar", null)?.let { showAvatar(Uri.parse(it)) }
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(56), dp(20), dp(32))
        }

        // Kartu profil
        val profileCard = glassCard().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(28))
        }
        avatar = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setOval(0, 0, v.width, v.height)
                }
            }
            clipToOutline = true
            setOnClickListener { pickAvatar.launch(arrayOf("image/*")) }
        }
        profileCard.addView(avatar, LinearLayout.LayoutParams(dp(112), dp(112)))

        nameView = text("Pengguna", 20f, true).apply { setPadding(0, dp(14), 0, 0) }
        profileCard.addView(nameView)
        profileCard.addView(text("Ketuk foto untuk mengganti", 13f, false, muted = true))
        column.addView(profileCard, matchWrap(bottom = 16))

        // Kartu AI
        val aiCard = glassCard()
        prompt = EditText(this).apply {
            hint = "Tulis instruksi untuk AI..."
            setHintTextColor(Color.parseColor("#80FFFFFF"))
            setTextColor(Color.WHITE)
            background = getDrawable(R.drawable.glass_input)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        aiCard.addView(prompt, matchWrap(bottom = 12))
        aiCard.addView(glassButton("Kirim ke AI") { askAi(prompt.text.toString()) }, matchWrap(bottom = 8))
        aiCard.addView(glassButton("Import ZIP") { pickZip.launch(arrayOf("application/zip")) }, matchWrap(bottom = 8))
        aiCard.addView(glassButton("Export ZIP") { createZip.launch("project.zip") }, matchWrap())
        column.addView(aiCard, matchWrap(bottom = 16))

        // Output
        val outCard = glassCard()
        output = text("Siap digunakan.", 14f, false, muted = true)
        outCard.addView(output)
        column.addView(outCard, matchWrap())

        scroll.addView(column)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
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

    private fun text(value: String, size: Float, bold: Boolean, muted: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(if (muted) Color.parseColor("#B3FFFFFF") else Color.WHITE)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun matchWrap(bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, 0, 0, dp(bottom)) }

    private fun showAvatar(uri: Uri) {
        try {
            avatar.setImageURI(uri)
        } catch (e: Exception) {
            log("Foto tidak bisa dibuka")
        }
    }

    // Placeholder: hubungkan ke backend yang memanggil Claude API.
    // Backend mengembalikan JSON: [{"path": "...", "content": "..."}]
    private fun askAi(text: String) {
        if (text.isBlank()) return
        log("Fitur AI belum dihubungkan. Pasang backend di sini.")
    }

    fun writeFiles(files: List<Pair<String, String>>) {
        files.forEach { (path, content) ->
            val target = File(workDir, path).canonicalFile
            if (!target.path.startsWith(workDir.canonicalPath)) return@forEach
            target.parentFile?.mkdirs()
            target.writeText(content)
        }
        log("${files.size} file ditulis")
    }

    private fun unzip(input: java.io.InputStream, dest: File) {
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val file = File(dest, entry.name).canonicalFile
                if (file.path.startsWith(dest.canonicalPath)) {
                    if (entry.isDirectory) file.mkdirs()
                    else {
                        file.parentFile?.mkdirs()
                        file.outputStream().use { zis.copyTo(it) }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun zipDirectory(src: File, out: java.io.OutputStream) {
        ZipOutputStream(out).use { zos ->
            src.walkTopDown().filter { it.isFile }.forEach { file ->
                zos.putNextEntry(ZipEntry(file.relativeTo(src).path))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun log(msg: String) {
        runOnUiThread {
            output.text = msg
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

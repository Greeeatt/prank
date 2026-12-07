package com.greeeatt.txtviewer

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val maxFileBytes = 8 * 1024 * 1024
    private var loadGeneration = 0

    private lateinit var statusView: TextView
    private lateinit var fileInfoView: TextView
    private lateinit var contentView: TextView
    private lateinit var openButton: Button
    private lateinit var copyButton: Button
    private lateinit var scrollView: ScrollView
    private var currentText: String = ""
    private var fontSizeSp: Float = 16f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(13, 17, 23)
        window.navigationBarColor = Color.rgb(13, 17, 23)

        fontSizeSp = getSharedPreferences("viewer_settings", Context.MODE_PRIVATE)
            .getFloat("font_size", 16f).coerceIn(12f, 30f)

        setContentView(buildInterface())
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun buildInterface(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(13, 17, 23))
            setPadding(dp(18), dp(18), dp(18), dp(14))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBlock.addView(text("TV Viewer", 25f, Color.WHITE, true))
        titleBlock.addView(text("Лёгкий просмотрщик TXT-файлов", 13f, 0xFF9BA8B7.toInt(), false))
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))

        openButton = button("ОТКРЫТЬ TXT", 0xFF2563EB.toInt())
        openButton.setOnClickListener { chooseFile() }
        header.addView(openButton, LinearLayout.LayoutParams(-2, dp(46)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        statusView = text(
            "Выберите TXT-файл или откройте его через файловый менеджер.",
            14f,
            0xFFB7D0F5.toInt(),
            false
        ).apply {
            background = rounded(0xFF172435.toInt(), 12)
            setPadding(dp(13), dp(12), dp(13), dp(12))
        }
        root.addView(statusView, margin(-1, -2, 0, dp(16), 0, dp(10)))

        fileInfoView = text("Файл не выбран", 12f, 0xFF9BA8B7.toInt(), false)
        root.addView(fileInfoView, margin(-1, -2, 0, 0, 0, dp(8)))

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFF111821.toInt())
            clipToPadding = false
        }
        contentView = text(
            "Здесь появится содержимое текстового файла.",
            fontSizeSp,
            0xFFDCE5EF.toInt(),
            false
        ).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextIsSelectable(true)
            setPadding(dp(15), dp(16), dp(15), dp(20))
            setLineSpacing(dp(3).toFloat(), 1.0f)
            gravity = Gravity.TOP or Gravity.START
        }
        scrollView.addView(contentView, FrameLayout.LayoutParams(-1, -2))
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }

        val smaller = button("A−", 0xFF263445.toInt())
        smaller.setOnClickListener { changeFont(-1.5f) }
        bottom.addView(smaller, LinearLayout.LayoutParams(dp(54), dp(46)))

        val fontLabel = text("Размер текста", 12f, 0xFF9BA8B7.toInt(), false).apply {
            gravity = Gravity.CENTER
        }
        bottom.addView(fontLabel, LinearLayout.LayoutParams(0, dp(46), 1f))

        val larger = button("A+", 0xFF263445.toInt())
        larger.setOnClickListener { changeFont(1.5f) }
        bottom.addView(larger, LinearLayout.LayoutParams(dp(54), dp(46)))

        copyButton = button("КОПИРОВАТЬ", 0xFF263445.toInt()).apply {
            isEnabled = false
            alpha = 0.55f
            setOnClickListener { copyText() }
        }
        bottom.addView(copyButton, LinearLayout.LayoutParams(-2, dp(46)).apply {
            leftMargin = dp(8)
        })

        root.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        return root
    }

    private fun chooseFile() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "text/plain",
                "text/*",
                "application/octet-stream"
            ))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(picker, REQUEST_OPEN_FILE)
        } catch (_: Exception) {
            showStatus("На устройстве не найден системный выбор файлов.")
        }
    }

    @Deprecated("Use Activity Result APIs in a future migration")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_OPEN_FILE && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                val flags = data.flags and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                try {
                    if ((flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                } catch (_: SecurityException) {
                    // The selected document can still be read during this session.
                }
                loadDocument(uri)
            }
        }
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val uri = when (incoming.action) {
            Intent.ACTION_VIEW -> incoming.data
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                incoming.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            }
            else -> null
        }
        if (uri != null) loadDocument(uri)
    }

    private fun loadDocument(uri: Uri) {
        val generation = ++loadGeneration
        openButton.isEnabled = false
        copyButton.isEnabled = false
        showStatus("Открываю файл…")
        io.execute {
            try {
                val name = queryDisplayName(uri)
                val mime = contentResolver.getType(uri).orEmpty().lowercase()
                if (!name.endsWith(".txt", ignoreCase = true) &&
                    mime != "text/plain" && !mime.startsWith("text/")
                ) {
                    throw IOException(
                        "Поддерживаются TXT-файлы. Получен тип: " +
                            if (mime.isBlank()) "неизвестен" else mime
                    )
                }

                val bytes = readLimited(uri)
                val decoded = decodeText(bytes)
                val sizeLabel = formatSize(bytes.size.toLong())
                runOnUiThread {
                    if (generation != loadGeneration || isFinishing) return@runOnUiThread
                    currentText = decoded.first
                    contentView.text = currentText
                    contentView.textSize = fontSizeSp
                    fileInfoView.text = name + "  •  " + sizeLabel + "  •  " + decoded.second
                    showStatus("Файл открыт")
                    copyButton.isEnabled = currentText.isNotEmpty()
                    copyButton.alpha = if (currentText.isNotEmpty()) 1f else 0.55f
                    openButton.isEnabled = true
                    scrollView.scrollTo(0, 0)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (generation != loadGeneration || isFinishing) return@runOnUiThread
                    currentText = ""
                    contentView.text = "Не удалось открыть файл.\n\n" +
                        (error.message ?: error.javaClass.simpleName)
                    fileInfoView.text = queryDisplayNameSafely(uri)
                    showStatus("Ошибка чтения TXT")
                    copyButton.isEnabled = false
                    copyButton.alpha = 0.55f
                    openButton.isEnabled = true
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val value = cursor.getString(index)
                    if (!value.isNullOrBlank()) return value
                }
            }
        } finally {
            cursor?.close()
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "document.txt"
    }

    private fun queryDisplayNameSafely(uri: Uri): String =
        runCatching { queryDisplayName(uri) }.getOrDefault("TXT-файл")

    private fun readLimited(uri: Uri): ByteArray {
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Не удалось открыть поток файла.")
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxFileBytes) {
                    throw IOException(
                        "Файл превышает лимит 8 МБ. Для очень больших файлов используйте специализированный просмотрщик."
                    )
                }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun decodeText(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8) to "UTF-8 BOM"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16 LE"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16 BE"
        }

        try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return decoder.decode(ByteBuffer.wrap(bytes)).toString() to "UTF-8"
        } catch (_: CharacterCodingException) {
            return String(bytes, charset("windows-1251")) to "Windows-1251"
        }
    }

    private fun changeFont(delta: Float) {
        fontSizeSp = (fontSizeSp + delta).coerceIn(12f, 30f)
        contentView.textSize = fontSizeSp
        getSharedPreferences("viewer_settings", Context.MODE_PRIVATE)
            .edit().putFloat("font_size", fontSizeSp).apply()
    }

    private fun copyText() {
        if (currentText.isEmpty()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("TV Viewer text", currentText))
        Toast.makeText(this, "Текст скопирован", Toast.LENGTH_SHORT).show()
    }

    private fun showStatus(message: String) {
        statusView.text = message
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun button(value: String, color: Int): Button =
        Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            minHeight = dp(42)
            background = rounded(color, 11)
            stateListAnimator = null
        }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun margin(
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height).apply {
            setMargins(left, top, right, bottom)
        }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> bytes.toString() + " Б"
        bytes < 1024 * 1024 -> String.format("%.1f КБ", bytes / 1024f)
        else -> String.format("%.2f МБ", bytes / (1024f * 1024f))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        loadGeneration++
        io.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_OPEN_FILE = 410
    }
}

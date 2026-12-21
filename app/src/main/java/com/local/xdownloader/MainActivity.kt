package com.local.xdownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var etUrl: EditText
    private lateinit var btnPaste: Button
    private lateinit var btnClear: Button
    private lateinit var rgQuality: RadioGroup
    private lateinit var btnDownload: Button
    private lateinit var btnClearHistory: Button
    private lateinit var btnUpdate: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var lvHistory: ListView

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var isDownloading = false

    private data class HistoryItem(
        val fileName: String,
        val quality: String,
        val dateText: String,
        val uriString: String
    )

    private val historyItems = mutableListOf<HistoryItem>()
    private val historyDisplay = mutableListOf<String>()
    private lateinit var historyAdapter: ArrayAdapter<String>
    private lateinit var tvCookiesStatus: TextView

    private val pickCookiesLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val cookieFile = File(filesDir, "cookies.txt")
                contentResolver.openInputStream(uri)?.use { input ->
                    cookieFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                updateCookiesStatus()
                Toast.makeText(this, "cookies.txt berhasil diimpor", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal impor: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateCookiesStatus() {
        val cookieFile = File(filesDir, "cookies.txt")
        if (cookieFile.exists() && cookieFile.length() > 0) {
            tvCookiesStatus.text = "Cookies: Aktif (${cookieFile.length()} bytes)"
        } else {
            tvCookiesStatus.text = "Cookies: Belum diimpor"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvCookiesStatus = findViewById(R.id.tvCookiesStatus)
        val btnImportCookies = findViewById<Button>(R.id.btnImportCookies)

        updateCookiesStatus()

        btnImportCookies.setOnClickListener {
            pickCookiesLauncher.launch("*/*")
        }

        etUrl = findViewById(R.id.etUrl)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        rgQuality = findViewById(R.id.rgQuality)
        btnDownload = findViewById(R.id.btnDownload)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        btnUpdate = findViewById(R.id.btnUpdate)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        lvHistory = findViewById(R.id.lvHistory)

        historyAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, historyDisplay)
        lvHistory.adapter = historyAdapter
        loadHistory()

        lvHistory.setOnItemClickListener { _, _, position, _ ->
            val item = historyItems.getOrNull(position) ?: return@setOnItemClickListener
            openSavedVideo(item)
        }

        btnClearHistory.setOnClickListener {
            historyItems.clear()
            saveHistory()
            refreshHistoryList()
            Toast.makeText(this, "Riwayat dibersihkan", Toast.LENGTH_SHORT).show()
        }

        requestLegacyStorageIfNeeded()
        handleShareIntent(intent)
        initEngine()

        btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val url = extractUrl(text)
            if (url.isNotBlank()) {
                etUrl.setText(url)
            } else {
                Toast.makeText(this, "Tidak ada link di clipboard", Toast.LENGTH_SHORT).show()
            }
        }

        btnClear.setOnClickListener {
            etUrl.setText("")
        }

        btnDownload.setOnClickListener {
            val url = extractUrl(etUrl.text.toString())
            if (url.isBlank()) {
                Toast.makeText(this, "Masukkan link postingan X terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!isDownloading) {
                startDownload(url)
            }
        }

        btnUpdate.setOnClickListener {
            if (!isDownloading) {
                updateEngine()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val url = extractUrl(sharedText)
            if (url.isNotBlank()) {
                etUrl.setText(url)
            }
        }
    }

    private fun extractUrl(text: String): String {
        val regex = Regex("""https?://\S+""")
        return regex.find(text.trim())?.value ?: text.trim()
    }

    private fun getSelectedQuality(): Pair<String, String> {
        return when (rgQuality.checkedRadioButtonId) {
            R.id.rb1080 -> "1080p" to "bv*[height<=1080][ext=mp4]+ba[ext=m4a]/b[height<=1080][ext=mp4]/bv*[height<=1080]+ba/b[height<=1080]/b"
            R.id.rb720 -> "720p" to "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720][ext=mp4]/bv*[height<=720]+ba/b[height<=720]/b"
            R.id.rb480 -> "480p" to "bv*[height<=480][ext=mp4]+ba[ext=m4a]/b[height<=480][ext=mp4]/bv*[height<=480]+ba/b[height<=480]/b"
            else -> "Terbaik" to "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
        }
    }

    private fun requestLegacyStorageIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    100
                )
            }
        }
    }

    private fun initEngine() {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().init(applicationContext)
                    FFmpeg.getInstance().init(applicationContext)
                }
                tvStatus.text = "Siap digunakan. Pilih kualitas lalu tekan Download."
                btnDownload.isEnabled = true
                btnUpdate.isEnabled = true
            } catch (e: Exception) {
                tvStatus.text = "Gagal inisialisasi engine: ${e.message}"
            }
        }
    }

    private fun startDownload(url: String) {
        val (qualityLabel, formatSelector) = getSelectedQuality()

        isDownloading = true
        btnDownload.isEnabled = false
        btnUpdate.isEnabled = false
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        tvStatus.text = "Mengambil info video ($qualityLabel)..."

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val tempDir = File(cacheDir, "x_temp").apply {
                        if (exists()) deleteRecursively()
                        mkdirs()
                    }

                    val request = YoutubeDLRequest(url).apply {
                        addOption("-o", "${tempDir.absolutePath}/x_%(id)s.%(ext)s")
                        addOption("-f", formatSelector)
                        addOption("--merge-output-format", "mp4")
                        addOption("--no-mtime")
                    }
val cookieFile = File(filesDir, "cookies.txt")
if (cookieFile.exists() && cookieFile.length() > 0) {
    request.addOption("--cookies", cookieFile.absolutePath)
}

                    YoutubeDL.getInstance().execute(request, "x_dl") { progress, etaInSeconds, _ ->
                        runOnUiThread {
                            if (progress >= 0f) {
                                progressBar.isIndeterminate = false
                                progressBar.progress = progress.toInt().coerceIn(0, 100)
                                tvStatus.text = "Mengunduh ($qualityLabel): ${progress.toInt()}% (sisa ~${etaInSeconds}d)"
                            }
                        }
                    }

                    val downloadedFile = tempDir.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") }
                        ?.maxByOrNull { it.lastModified() }
                        ?: throw IllegalStateException("File video tidak ditemukan setelah unduhan.")

                    val finalName = "X_${qualityLabel}_${System.currentTimeMillis()}.mp4"
                    val savedUri = saveToDownloads(downloadedFile, finalName)
                    tempDir.deleteRecursively()
                    Pair(finalName, savedUri)
                }

                val (savedFileName, savedUri) = result
                val timeNow = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date())
                historyItems.add(0, HistoryItem(savedFileName, qualityLabel, timeNow, savedUri))
                if (historyItems.size > 30) {
                    historyItems.removeAt(historyItems.lastIndex)
                }
                saveHistory()
                refreshHistoryList()

                progressBar.isIndeterminate = false
                progressBar.progress = 100
                tvStatus.text = "Selesai! Tersimpan di Download/XDownloader/$savedFileName"
                Toast.makeText(this@MainActivity, "Video berhasil diunduh!", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                tvStatus.text = "Gagal mengunduh: ${e.message}"
            } finally {
                isDownloading = false
                btnDownload.isEnabled = true
                btnUpdate.isEnabled = true
            }
        }
    }

    private fun saveToDownloads(sourceFile: File, fileName: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/XDownloader")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Gagal membuat file di folder Download.")
            contentResolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            }
            return uri.toString()
        } else {
            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "XDownloader"
            ).apply { mkdirs() }
            val destFile = File(targetDir, fileName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
            return ""
        }
    }

    private fun openSavedVideo(item: HistoryItem) {
        if (item.uriString.isBlank()) {
            Toast.makeText(this, "Buka lewat Galeri / Download/XDownloader/${item.fileName}", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(item.uriString), "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Video tidak ditemukan atau sudah dipindahkan.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadHistory() {
        val prefs = getSharedPreferences("x_downloader_prefs", Context.MODE_PRIVATE)
        val jsonText = prefs.getString("history", "[]") ?: "[]"
        historyItems.clear()
        try {
            val array = JSONArray(jsonText)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                historyItems.add(
                    HistoryItem(
                        fileName = obj.optString("fileName"),
                        quality = obj.optString("quality"),
                        dateText = obj.optString("dateText"),
                        uriString = obj.optString("uriString")
                    )
                )
            }
        } catch (_: Exception) {
        }
        refreshHistoryList()
    }

    private fun saveHistory() {
        val array = JSONArray()
        for (item in historyItems) {
            val obj = JSONObject().apply {
                put("fileName", item.fileName)
                put("quality", item.quality)
                put("dateText", item.dateText)
                put("uriString", item.uriString)
            }
            array.put(obj)
        }
        getSharedPreferences("x_downloader_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("history", array.toString())
            .apply()
    }

    private fun refreshHistoryList() {
        historyDisplay.clear()
        for (item in historyItems) {
            historyDisplay.add("${item.fileName}\n${item.quality} • ${item.dateText}")
        }
        historyAdapter.notifyDataSetChanged()
    }

    private fun updateEngine() {
        btnDownload.isEnabled = false
        btnUpdate.isEnabled = false
        tvStatus.text = "Memeriksa pembaruan yt-dlp..."

        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().updateYoutubeDL(
                        applicationContext,
                        YoutubeDL.UpdateChannel.STABLE
                    )
                }
                tvStatus.text = "Update yt-dlp: $status"
            } catch (e: Exception) {
                tvStatus.text = "Gagal update yt-dlp: ${e.message}"
            } finally {
                btnDownload.isEnabled = true
                btnUpdate.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }
}

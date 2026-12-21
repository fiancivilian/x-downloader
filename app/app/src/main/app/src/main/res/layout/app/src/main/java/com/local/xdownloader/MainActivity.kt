package com.local.xdownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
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
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var etUrl: EditText
    private lateinit var btnPaste: Button
    private lateinit var btnClear: Button
    private lateinit var btnDownload: Button
    private lateinit var btnUpdate: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var isDownloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etUrl = findViewById(R.id.etUrl)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        btnDownload = findViewById(R.id.btnDownload)
        btnUpdate = findViewById(R.id.btnUpdate)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)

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
                tvStatus.text = "Siap digunakan. Tempel link X lalu tekan Download."
                btnDownload.isEnabled = true
                btnUpdate.isEnabled = true
            } catch (e: Exception) {
                tvStatus.text = "Gagal inisialisasi engine: ${e.message}"
            }
        }
    }

    private fun startDownload(url: String) {
        isDownloading = true
        btnDownload.isEnabled = false
        btnUpdate.isEnabled = false
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        tvStatus.text = "Mengambil info video..."

        scope.launch {
            try {
                val savedFileName = withContext(Dispatchers.IO) {
                    val tempDir = File(cacheDir, "x_temp").apply {
                        if (exists()) deleteRecursively()
                        mkdirs()
                    }

                    val request = YoutubeDLRequest(url).apply {
                        addOption("-o", "${tempDir.absolutePath}/x_%(id)s.%(ext)s")
                        addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b")
                        addOption("--merge-output-format", "mp4")
                        addOption("--no-mtime")
                    }

                    YoutubeDL.getInstance().execute(request, "x_dl") { progress, etaInSeconds, _ ->
                        runOnUiThread {
                            if (progress >= 0f) {
                                progressBar.isIndeterminate = false
                                progressBar.progress = progress.toInt().coerceIn(0, 100)
                                tvStatus.text = "Mengunduh: ${progress.toInt()}% (sisa ~${etaInSeconds}d)"
                            }
                        }
                    }

                    val downloadedFile = tempDir.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") }
                        ?.maxByOrNull { it.lastModified() }
                        ?: throw IllegalStateException("File video tidak ditemukan setelah unduhan.")

                    val finalName = "X_${System.currentTimeMillis()}.mp4"
                    saveToDownloads(downloadedFile, finalName)
                    tempDir.deleteRecursively()
                    finalName
                }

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

    private fun saveToDownloads(sourceFile: File, fileName: String) {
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
        } else {
            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "XDownloader"
            ).apply { mkdirs() }
            val destFile = File(targetDir, fileName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
        }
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

package com.example.subtitleplayer

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.subtitleplayer.subtitles.OpenSubtitlesClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
class MainActivity : ComponentActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var videoNameView: TextView
    private lateinit var statusView: TextView
    private lateinit var syncStateView: TextView
    private lateinit var searchButton: Button

    private val speechMeter = SpeechMeter()
    private val handler = Handler(Looper.getMainLooper())
    private var selectedVideo: Uri? = null
    private var selectedSubtitle: Uri? = null
    private var sourceSubtitleFile: File? = null
    private var selectedVideoName: String = ""
    private var syncAppliedForSubtitle = false
    private var syncInProgress = false
    private var lastSyncAttemptAt = -30_000L

    private val preferences by lazy {
        getSharedPreferences("subtitle_player_private", MODE_PRIVATE)
    }

    private val syncTicker = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.isPlaying) maybeAutoSync()
            handler.postDelayed(this, 12_000L)
        }
    }

    private val videoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadPermission(uri)
            selectedVideo = uri
            selectedVideoName = OpenSubtitlesClient.displayName(this, uri)
            videoNameView.text = selectedVideoName
            selectedSubtitle = null
            sourceSubtitleFile = null
            syncAppliedForSubtitle = false
            syncInProgress = false
            lastSyncAttemptAt = -30_000L
            speechMeter.reset()
            player.stop()
            player.clearMediaItems()
            loadCurrentMedia()
            val key = preferences.getString(KEY_API, "").orEmpty()
            if (key.isNotBlank()) searchAndApplyArabicSubtitle()
            else {
                setSyncState("الفيديو جاهز. أضف مفتاح OpenSubtitles للبحث التلقائي.")
                setStatus("اختر مفتاح API من الإعدادات لتفعيل تنزيل الترجمة العربية تلقائيًا.")
            }
        }
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadPermission(uri)
            lifecycleScope.launch {
                try {
                    val name = OpenSubtitlesClient.displayName(this@MainActivity, uri)
                    val mime = subtitleMimeType(name)
                    if (mime == null) {
                        showToast("الصيغ المدعومة: SRT وVTT وSSA وASS")
                        return@launch
                    }
                    val copied = withContext(Dispatchers.IO) {
                        val folder = File(filesDir, "subtitles/original").apply { mkdirs() }
                        val extension = name.substringAfterLast('.', "srt").lowercase()
                        val target = File(folder, "manual_${System.currentTimeMillis()}.$extension")
                        contentResolver.openInputStream(uri)?.use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        } ?: error("تعذر قراءة ملف الترجمة.")
                        target
                    }
                    sourceSubtitleFile = copied
                    selectedSubtitle = Uri.fromFile(copied)
                    syncAppliedForSubtitle = false
                    lastSyncAttemptAt = -30_000L
                    loadCurrentMedia()
                    setSyncState("تمت إضافة الترجمة. سيحلل التطبيق الحوار لمزامنتها تلقائيًا.")
                    setStatus("الترجمة: ${copied.name}")
                    maybeAutoSync()
                } catch (error: Exception) {
                    setStatus(error.message ?: "تعذر فتح ملف الترجمة.")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        videoNameView = findViewById(R.id.tvVideoName)
        statusView = findViewById(R.id.tvStatus)
        syncStateView = findViewById(R.id.tvSyncState)
        searchButton = findViewById(R.id.btnSearchSubtitle)

        player = ExoPlayer.Builder(this, SpeechMeterRenderersFactory(this, speechMeter)).build().also { exoPlayer ->
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setPreferredTextLanguage("ar")
                .build()
        }
        playerView.player = player

        findViewById<Button>(R.id.btnOpenVideo).setOnClickListener {
            videoPicker.launch(arrayOf("video/*"))
        }
        findViewById<Button>(R.id.btnAddSubtitle).setOnClickListener {
            if (selectedVideo == null) showToast("اختر فيديو أولاً")
            else subtitlePicker.launch(arrayOf("*/*"))
        }
        searchButton.setOnClickListener {
            if (selectedVideo == null) showToast("اختر فيديو أولاً")
            else if (preferences.getString(KEY_API, "").isNullOrBlank()) showApiKeyDialog()
            else searchAndApplyArabicSubtitle()
        }
        findViewById<Button>(R.id.btnApiKey).setOnClickListener { showApiKeyDialog() }
        setSyncState("جاهز — اختر فيديو لبدء المشاهدة.")
    }

    private fun persistReadPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some providers do not support persistent permissions.
        }
    }

    private fun loadCurrentMedia() {
        val videoUri = selectedVideo ?: return
        val previousPosition = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.isPlaying || player.playWhenReady
        val item = MediaItem.Builder().setUri(videoUri)

        selectedSubtitle?.let { subtitleUri ->
            val name = sourceSubtitleFile?.name ?: OpenSubtitlesClient.displayName(this, subtitleUri)
            val mime = subtitleMimeType(name)
            if (mime != null) {
                item.setSubtitleConfigurations(
                    listOf(
                        MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                            .setMimeType(mime)
                            .setLanguage("ar")
                            .setLabel("العربية")
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build()
                    )
                )
            }
        }

        player.setMediaItem(item.build(), previousPosition)
        player.prepare()
        player.playWhenReady = wasPlaying || previousPosition == 0L
    }

    private fun searchAndApplyArabicSubtitle() {
        val videoUri = selectedVideo ?: return
        val apiKey = preferences.getString(KEY_API, "").orEmpty()
        if (apiKey.isBlank()) {
            showApiKeyDialog()
            return
        }

        searchButton.isEnabled = false
        searchButton.text = "جاري البحث..."
        setSyncState("نبحث عن ترجمة عربية مناسبة للفيديو...")
        setStatus("يتم البحث باستخدام بصمة الملف واسم الفيلم.")

        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OpenSubtitlesClient.findAndDownload(
                        context = this@MainActivity,
                        videoUri = videoUri,
                        videoName = selectedVideoName,
                        apiKey = apiKey
                    )
                }
                sourceSubtitleFile = result.file
                selectedSubtitle = Uri.fromFile(result.file)
                syncAppliedForSubtitle = false
                syncInProgress = false
                lastSyncAttemptAt = -30_000L
                loadCurrentMedia()
                val matchText = if (result.exactHashMatch) "مطابقة بصمة الملف" else "مطابقة اسم الفيلم"
                setSyncState("تم تنزيل الترجمة العربية ($matchText). نبدأ تحليل الحوار للمزامنة.")
                setStatus("الترجمة: ${result.file.name}")
                maybeAutoSync()
            } catch (error: Exception) {
                setSyncState("لم نعثر على ترجمة تلقائيًا.")
                setStatus(error.message ?: "تعذر العثور على ترجمة مناسبة.")
            } finally {
                searchButton.isEnabled = true
                searchButton.text = "ابحث عن ترجمة عربية"
            }
        }
    }

    private fun maybeAutoSync() {
        val source = sourceSubtitleFile ?: return
        if (selectedVideo == null || syncAppliedForSubtitle || syncInProgress) return
        val position = player.currentPosition
        if (position < 90_000L || position - lastSyncAttemptAt < 30_000L) return
        lastSyncAttemptAt = position

        val levels = speechMeter.snapshot()
        val measured = levels.count { it >= 0f }
        if (measured < 900) {
            setSyncState("نحلل صوت الحوار... نحتاج إلى عينة أطول قبل ضبط التوقيت.")
            return
        }

        syncInProgress = true
        setSyncState("جارٍ تحليل الحوار ومقارنة توقيت أسطر الترجمة...")
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val cues = SubSync.cues(source.readText(Charsets.UTF_8))
                    if (cues.isEmpty()) return@withContext null
                    val fit = SubSync.fit(levels, cues) ?: return@withContext null
                    val strong = fit.sharp >= 6.5 && fit.ratio >= 1.6
                    if (strong || SubSync.halvesAgree(levels, cues, fit)) fit else null
                }

                if (result == null) {
                    setSyncState("لم تتأكد المطابقة بعد. سنواصل التحليل دون تغيير توقيت الترجمة.")
                    return@launch
                }

                val syncedFile = withContext(Dispatchers.IO) {
                    SubtitleTimeline.writeSyncedCopy(source, result, File(filesDir, "subtitles/synced"))
                }
                val wasPlaying = player.isPlaying || player.playWhenReady
                selectedSubtitle = Uri.fromFile(syncedFile)
                syncAppliedForSubtitle = true
                loadCurrentMedia()
                if (wasPlaying) player.play()
                val offset = result.offsetMs / 1000.0
                setSyncState(
                    "اكتملت المزامنة تلقائيًا • إزاحة ${String.format("%.1f", offset)} ث • سرعة ${String.format("%.3f", result.rate)}×"
                )
                setStatus("تم حفظ نسخة الترجمة المضبوطة محليًا لهذا التشغيل.")
            } catch (error: Exception) {
                setSyncState("تعذر إكمال المزامنة التلقائية.")
                setStatus(error.message ?: "خطأ أثناء تحليل الترجمة.")
            } finally {
                syncInProgress = false
            }
        }
    }

    private fun showApiKeyDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "OpenSubtitles API Key"
            setText(preferences.getString(KEY_API, ""))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("مفتاح OpenSubtitles")
            .setMessage("أدخل مفتاح التطبيق من صفحة OpenSubtitles Consumers. يُحفظ المفتاح في مساحة التطبيق الخاصة.")
            .setView(input)
            .setNegativeButton("إلغاء", null)
            .setNeutralButton("حذف المفتاح") { _, _ ->
                preferences.edit().remove(KEY_API).apply()
                setStatus("تم حذف مفتاح API.")
            }
            .setPositiveButton("حفظ") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isNotEmpty()) {
                    preferences.edit().putString(KEY_API, key).apply()
                    setStatus("تم حفظ المفتاح.")
                    if (selectedVideo != null) searchAndApplyArabicSubtitle()
                }
            }
            .show()
    }

    private fun subtitleMimeType(fileName: String): String? =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> null
        }

    private fun setStatus(message: String) {
        statusView.text = message
    }

    private fun setSyncState(message: String) {
        syncStateView.text = message
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(syncTicker)
        handler.postDelayed(syncTicker, 12_000L)
    }

    override fun onStop() {
        handler.removeCallbacks(syncTicker)
        if (::player.isInitialized) player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        if (::player.isInitialized) {
            playerView.player = null
            player.release()
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_API = "opensubtitles_api_key"
    }
}

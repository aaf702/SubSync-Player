package com.example.subtitleplayer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.subtitleplayer.subtitles.OpenSubtitlesClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var videoNameView: TextView
    private lateinit var statusView: TextView
    private lateinit var searchButton: Button

    private var selectedVideo: Uri? = null
    private var selectedSubtitle: Uri? = null
    private var selectedVideoName: String = ""

    private val preferences by lazy {
        getSharedPreferences("subtitle_player_private", MODE_PRIVATE)
    }

    private val videoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadPermission(uri)
            selectedVideo = uri
            selectedVideoName = OpenSubtitlesClient.displayName(this, uri)
            videoNameView.text = selectedVideoName
            selectedSubtitle = null
            player.seekTo(0L)
            loadCurrentMedia()
            val key = preferences.getString(KEY_API, "").orEmpty()
            if (key.isNotBlank()) {
                searchAndApplyArabicSubtitle()
            } else {
                setStatus("تم فتح الفيديو. أضف مفتاح OpenSubtitles لتفعيل البحث التلقائي عن الترجمة.")
            }
        }
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadPermission(uri)
            val name = OpenSubtitlesClient.displayName(this, uri)
            val mime = subtitleMimeType(name)
            if (mime == null) {
                showToast("الصيغ المدعومة: SRT وVTT وSSA وASS")
                return@registerForActivityResult
            }
            selectedSubtitle = uri
            loadCurrentMedia()
            setStatus("تمت إضافة الترجمة: $name")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        videoNameView = findViewById(R.id.tvVideoName)
        statusView = findViewById(R.id.tvStatus)
        searchButton = findViewById(R.id.btnSearchSubtitle)

        player = ExoPlayer.Builder(this).build().also { exoPlayer ->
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
            if (selectedVideo == null) {
                showToast("اختر فيديو أولاً")
            } else {
                subtitlePicker.launch(arrayOf("*/*"))
            }
        }
        searchButton.setOnClickListener {
            if (selectedVideo == null) {
                showToast("اختر فيديو أولاً")
            } else if (preferences.getString(KEY_API, "").isNullOrBlank()) {
                showApiKeyDialog()
            } else {
                searchAndApplyArabicSubtitle()
            }
        }
        findViewById<Button>(R.id.btnApiKey).setOnClickListener { showApiKeyDialog() }
    }

    private fun persistReadPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some document providers do not offer persistable permissions. The current session can still read it.
        }
    }

    private fun loadCurrentMedia() {
        val videoUri = selectedVideo ?: return
        val previousPosition = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.isPlaying || player.playWhenReady

        val mediaItemBuilder = MediaItem.Builder().setUri(videoUri)
        selectedSubtitle?.let { subtitleUri ->
            val name = OpenSubtitlesClient.displayName(this, subtitleUri)
            val mime = subtitleMimeType(name)
            if (mime != null) {
                val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                    .setMimeType(mime)
                    .setLanguage("ar")
                    .setLabel("العربية")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                mediaItemBuilder.setSubtitleConfigurations(listOf(subtitleConfig))
            }
        }

        player.setMediaItem(mediaItemBuilder.build(), previousPosition)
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
        setStatus("يتم البحث عن ترجمة عربية مطابقة لملف الفيديو...")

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
                selectedSubtitle = Uri.fromFile(result.file)
                loadCurrentMedia()
                val matchText = if (result.exactHashMatch) "تطابق بصمة الملف" else "تطابق بالاسم"
                setStatus("تم تنزيل الترجمة العربية وتشغيلها ($matchText).")
            } catch (error: Exception) {
                setStatus(error.message ?: "تعذر العثور على ترجمة مناسبة.")
            } finally {
                searchButton.isEnabled = true
                searchButton.text = "ابحث عن ترجمة عربية"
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
            .setMessage("أدخل مفتاح التطبيق من صفحة OpenSubtitles Consumers. يُحفظ المفتاح داخل مساحة التطبيق الخاصة على هذا الجهاز.")
            .setView(input)
            .setNegativeButton("إلغاء", null)
            .setNeutralButton("حذف المفتاح") { _, _ ->
                preferences.edit().remove(KEY_API).apply()
                setStatus("تم حذف مفتاح API من التطبيق.")
            }
            .setPositiveButton("حفظ") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isNotEmpty()) {
                    preferences.edit().putString(KEY_API, key).apply()
                    setStatus("تم حفظ المفتاح. اضغط بحث عن ترجمة عربية.")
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

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onStop() {
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        playerView.player = null
        player.release()
        super.onDestroy()
    }

    companion object {
        private const val KEY_API = "opensubtitles_api_key"
    }
}

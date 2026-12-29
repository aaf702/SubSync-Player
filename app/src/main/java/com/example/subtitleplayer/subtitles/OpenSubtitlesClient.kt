package com.example.subtitleplayer.subtitles

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.ZipInputStream

object OpenSubtitlesClient {
    private const val BASE_URL = "https://api.opensubtitles.com/api/v1"
    private const val USER_AGENT = "SubSyncPlayer v0.1.0"

    private val http = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    data class DownloadedSubtitle(
        val file: File,
        val exactHashMatch: Boolean,
        val releaseName: String
    )

    fun displayName(context: Context, uri: Uri): String {
        var result = uri.lastPathSegment?.substringAfterLast('/') ?: "ملف"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) result = cursor.getString(index) ?: result
            }
        }
        return result
    }

    fun findAndDownload(
        context: Context,
        videoUri: Uri,
        videoName: String,
        apiKey: String
    ): DownloadedSubtitle {
        require(apiKey.isNotBlank()) { "أدخل مفتاح OpenSubtitles API أولاً." }

        val movieHash = OpenSubtitlesHash.calculate(context, videoUri)
        val query = cleanMovieTitle(videoName)
        val candidates = search(apiKey, query, movieHash)
            .ifEmpty { if (movieHash != null) search(apiKey, query, null) else emptyList() }

        if (candidates.isEmpty()) {
            throw IllegalStateException("لم أجد ترجمة عربية لهذا الملف. تأكد من اسم الفيلم أو رقم السنة.")
        }

        val best = candidates.maxWithOrNull(
            compareBy<SubtitleCandidate> { it.hashMatch }
                .thenBy { it.trusted }
                .thenBy { !it.machineTranslated }
                .thenBy { it.downloadCount }
        ) ?: throw IllegalStateException("لم أجد ملف ترجمة قابلًا للتنزيل.")

        val downloadUrl = requestDownloadUrl(apiKey, best.fileId)
        val subtitleBytes = downloadFile(downloadUrl)
        val folder = File(context.filesDir, "subtitles").apply { mkdirs() }
        val savedFile = saveSubtitle(folder, subtitleBytes, best.fileName, query)

        return DownloadedSubtitle(savedFile, best.hashMatch, best.releaseName)
    }

    private data class SubtitleCandidate(
        val fileId: Long,
        val fileName: String,
        val hashMatch: Boolean,
        val trusted: Boolean,
        val machineTranslated: Boolean,
        val downloadCount: Int,
        val releaseName: String
    )

    private fun search(apiKey: String, title: String, movieHash: String?): List<SubtitleCandidate> {
        val params = sortedMapOf<String, String>("languages" to "ar")
        if (movieHash != null) params["moviehash"] = movieHash
        if (title.isNotBlank()) params["query"] = title.lowercase(Locale.ROOT)

        val queryString = params.entries.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, "UTF-8")}"
        }
        val request = Request.Builder()
            .url("$BASE_URL/subtitles?$queryString")
            .header("Api-Key", apiKey)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val root = JSONObject(execute(request))
        val data = root.optJSONArray("data") ?: JSONArray()
        val results = mutableListOf<SubtitleCandidate>()

        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: continue
            val attributes = item.optJSONObject("attributes") ?: continue
            if (!attributes.optString("language").equals("ar", ignoreCase = true)) continue

            val files = attributes.optJSONArray("files") ?: continue
            val subtitleFile = (0 until files.length())
                .mapNotNull { files.optJSONObject(it) }
                .firstOrNull { file ->
                    val name = file.optString("file_name").lowercase(Locale.ROOT)
                    name.endsWith(".srt") || name.endsWith(".vtt") ||
                        name.endsWith(".ass") || name.endsWith(".ssa")
                } ?: continue

            val fileId = subtitleFile.optLong("file_id", -1L)
            if (fileId <= 0L) continue

            results += SubtitleCandidate(
                fileId = fileId,
                fileName = subtitleFile.optString("file_name", "subtitle.srt"),
                hashMatch = item.optBoolean("moviehash_match") ||
                    attributes.optBoolean("moviehash_match"),
                trusted = attributes.optBoolean("from_trusted"),
                machineTranslated = attributes.optBoolean("machine_translated"),
                downloadCount = attributes.optInt("download_count"),
                releaseName = attributes.optString("release", "")
            )
        }
        return results
    }

    private fun requestDownloadUrl(apiKey: String, fileId: Long): String {
        val json = JSONObject().put("file_id", fileId).toString()
        val request = Request.Builder()
            .url("$BASE_URL/download")
            .header("Api-Key", apiKey)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val response = JSONObject(execute(request))
        return response.optString("link").takeIf { it.startsWith("https://") }
            ?: throw IllegalStateException(
                response.optString("message", "فشل OpenSubtitles في تجهيز ملف الترجمة.")
            )
    }

    private fun downloadFile(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("فشل تنزيل الترجمة: HTTP ${response.code}")
            }
            return response.body?.bytes()
                ?: throw IllegalStateException("استجابة تنزيل الترجمة فارغة.")
        }
    }

    private fun execute(request: Request): String {
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(body).optString("message") }.getOrNull()
                throw IllegalStateException(
                    message?.takeIf { it.isNotBlank() }
                        ?: "OpenSubtitles رفض الطلب: HTTP ${response.code}"
                )
            }
            return body
        }
    }

    private fun saveSubtitle(folder: File, bytes: ByteArray, remoteName: String, title: String): File {
        val zipSignature = bytes.size >= 4 &&
            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (zipSignature) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val extension = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (!entry.isDirectory && extension in setOf("srt", "vtt", "ass", "ssa")) {
                        val file = File(folder, "${safeFileName(title)}.$extension")
                        FileOutputStream(file).use { output -> zip.copyTo(output) }
                        return file
                    }
                }
            }
            throw IllegalStateException("ملف الترجمة المضغوط لا يحتوي على صيغة مدعومة.")
        }

        val extension = remoteName.substringAfterLast('.', "srt").lowercase(Locale.ROOT)
            .takeIf { it in setOf("srt", "vtt", "ass", "ssa") } ?: "srt"
        val file = File(folder, "${safeFileName(title)}.$extension")
        FileOutputStream(file).use { it.write(bytes) }
        return file
    }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('_', '.', '-')
        .take(80)
        .ifBlank { "subtitle" }

    private fun cleanMovieTitle(fileName: String): String {
        val withoutExtension = fileName.substringBeforeLast('.', fileName)
        return withoutExtension
            .replace(Regex("[._]+"), " ")
            .replace(
                Regex("(?i)\\b(2160p|1080p|720p|480p|4k|8k|bluray|blu-ray|web-dl|webrip|hdtv|dvdrip|x264|x265|h264|h265|hevc|aac|dts|proper|repack)\\b.*$"),
                ""
            )
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

private object OpenSubtitlesHash {
    private const val CHUNK_SIZE = 64 * 1024

    fun calculate(context: Context, uri: Uri): String? {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (_: Exception) {
            null
        } ?: return null

        return try {
            val stream = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            stream.channel.use { channel ->
                val size = channel.size()
                if (size < CHUNK_SIZE * 2L) return null

                var hash = size
                val block = ByteArray(CHUNK_SIZE)
                val offsets = longArrayOf(0L, size - CHUNK_SIZE)
                for (offset in offsets) {
                    channel.position(offset)
                    val buffer = java.nio.ByteBuffer.wrap(block)
                    while (buffer.hasRemaining()) {
                        val count = channel.read(buffer)
                        if (count <= 0) return null
                    }
                    var index = 0
                    while (index < CHUNK_SIZE) {
                        var word = 0L
                        for (byteIndex in 0 until 8) {
                            word = word or (
                                (block[index + byteIndex].toLong() and 0xffL) shl (byteIndex * 8)
                            )
                        }
                        hash += word
                        index += 8
                    }
                }
                java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
            }
        } catch (_: Exception) {
            null
        }
    }
}

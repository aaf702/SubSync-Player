package com.example.subtitleplayer

import java.io.File
import java.util.Locale

/** Applies the offset and optional frame-rate stretch found by SubSync to subtitle cue timestamps. */
object SubtitleTimeline {
    private val timestamp = Regex("""(?:(\\d+):)?(\\d{2}):(\\d{2})([,.])(\\d{1,3})""")

    fun writeSyncedCopy(source: File, fit: SubSync.Fit, outputDirectory: File): File {
        val original = source.readText(Charsets.UTF_8)
        val stretched = SubSync.rescale(original, fit.rate)
        val shifted = shiftCueTimes(stretched, fit.offsetMs)
        outputDirectory.mkdirs()
        val extension = source.extension.ifBlank { "srt" }
        val output = File(outputDirectory, "synced_${source.nameWithoutExtension}.$extension")
        output.writeText(shifted, Charsets.UTF_8)
        return output
    }

    private fun shiftCueTimes(text: String, offsetMs: Long): String {
        if (offsetMs == 0L) return text
        return text.lineSequence().joinToString("\\n") { line ->
            if (!line.contains("-->") && !line.startsWith("Dialogue:")) line
            else timestamp.replace(line) { match ->
                val hours = match.groupValues[1].toLongOrNull() ?: 0L
                val minutes = match.groupValues[2].toLong()
                val seconds = match.groupValues[3].toLong()
                val fraction = match.groupValues[5]
                val fractionMs = fraction.toLong() * when (fraction.length) {
                    1 -> 100L
                    2 -> 10L
                    else -> 1L
                }
                val shifted = ((hours * 3600 + minutes * 60 + seconds) * 1000L + fractionMs + offsetMs)
                    .coerceAtLeast(0L)
                val h = shifted / 3_600_000L
                val m = shifted / 60_000L % 60
                val s = shifted / 1000L % 60
                val ms = shifted % 1000
                val fractionOut = when (fraction.length) {
                    1 -> (ms / 100).toString()
                    2 -> String.format(Locale.ROOT, "%02d", ms / 10)
                    else -> String.format(Locale.ROOT, "%03d", ms)
                }
                val hasHours = match.groupValues[1].isNotEmpty() || h > 0
                val hourText = if (!hasHours) "" else if (match.groupValues[1].length == 1) "$h:" else String.format(Locale.ROOT, "%02d:", h)
                hourText + String.format(Locale.ROOT, "%02d:%02d", m, s) + match.groupValues[4] + fractionOut
            }
        }
    }
}

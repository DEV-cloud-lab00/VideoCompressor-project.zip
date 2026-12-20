package com.videocompressor.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.min

data class SourceInfo(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val fps: Double,
    val durationMs: Long,
    val fileSize: Long,
    val mime: String,
    val hasAudio: Boolean,
    val hdr: Boolean,
) {
    private val rotated get() = rotation == 90 || rotation == 270
    val displayWidth get() = if (rotated) height else width
    val displayHeight get() = if (rotated) width else height

    val durationText: String
        get() {
            val s = durationMs / 1000
            return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
            else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
        }
}

data class Preset(
    val id: String,
    val name: String,
    val tagline: String,
    val recommended: Boolean,
    val upscale: Boolean,
    val codec: String,
    val width: Int,
    val height: Int,
    val videoBitrate: Long,
    val estBytes: Long,
    val savingsPct: Int,
    val warnings: List<String>,
    /** The exact plan JSON handed back to Rust when compressing. */
    val planJson: String,
) {
    val codecLabel get() = if (codec == "video/hevc") "HEVC" else "H.264"
    val resolutionLabel: String
        get() {
            val short = min(width, height)
            return if (short >= 2000) "4K" else "${short}p"
        }
}

data class ProbeResult(val source: SourceInfo, val presets: List<Preset>)

data class CompressResult(
    val ok: Boolean,
    val cancelled: Boolean,
    val error: String?,
    val outBytes: Long,
    val codec: String,
    val encoder: String,
    val warnings: List<String>,
)

object Parse {
    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    fun probe(json: String): Result<ProbeResult> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) error(root.getString("error"))
        val s = root.getJSONObject("source")
        val source = SourceInfo(
            width = s.getInt("width"),
            height = s.getInt("height"),
            rotation = s.getInt("rotation"),
            fps = s.getDouble("fps"),
            durationMs = s.getLong("duration_ms"),
            fileSize = s.getLong("file_size"),
            mime = s.getString("mime"),
            hasAudio = s.getBoolean("has_audio"),
            hdr = s.getBoolean("hdr"),
        )
        val arr = root.getJSONArray("plans")
        val presets = List(arr.length()) { i ->
            val p = arr.getJSONObject(i)
            Preset(
                id = p.getString("id"),
                name = p.getString("name"),
                tagline = p.getString("tagline"),
                recommended = p.getBoolean("recommended"),
                upscale = p.getBoolean("upscale"),
                codec = p.getString("codec"),
                width = p.getInt("width"),
                height = p.getInt("height"),
                videoBitrate = p.getLong("video_bitrate"),
                estBytes = p.getLong("est_bytes"),
                savingsPct = p.getInt("savings_pct"),
                warnings = p.getJSONArray("warnings").strings(),
                planJson = p.toString(),
            )
        }
        ProbeResult(source, presets)
    }

    fun result(json: String): CompressResult = try {
        val r = JSONObject(json)
        CompressResult(
            ok = r.optBoolean("ok", false),
            cancelled = r.optBoolean("cancelled", false),
            error = if (r.isNull("error")) null else r.optString("error"),
            outBytes = r.optLong("out_bytes", 0),
            codec = r.optString("codec", ""),
            encoder = r.optString("encoder", ""),
            warnings = r.optJSONArray("warnings")?.strings() ?: emptyList(),
        )
    } catch (e: Exception) {
        CompressResult(false, false, "Unexpected response from the compressor", 0, "", "", emptyList())
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024))
    else -> String.format(Locale.US, "%d KB", b / 1024)
}

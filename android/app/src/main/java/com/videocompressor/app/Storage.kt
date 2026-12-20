package com.videocompressor.app

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlin.math.abs

object Storage {
    const val MOVIES_SUBDIR = "VideoCompressor"

    fun freeBytes(dir: File): Long = StatFs(dir.path).availableBytes

    /** Returns null if the file looks like a valid video of the expected length, else a message. */
    fun verifyOutput(file: File, expectedMs: Long): String? {
        if (!file.exists() || file.length() < 1024) return "The compressed file is empty."
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: return "The compressed file cannot be read."
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            if (w <= 0) return "The compressed file has no video."
            val tolerance = maxOf(1500L, expectedMs / 20)
            if (abs(dur - expectedMs) > tolerance) {
                "The compressed video has the wrong length (${dur / 1000}s instead of ${expectedMs / 1000}s)."
            } else null
        } catch (e: Exception) {
            "The compressed file failed its check: ${e.message}"
        } finally {
            runCatching { r.release() }
        }
    }

    fun outputName(original: String, presetId: String): String {
        val base = original.substringBeforeLast('.', original)
            .replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "video" }.take(60)
        return "${base}_$presetId.mp4"
    }

    /**
     * Android 10+: MediaStore, Movies/VideoCompressor, no permission needed.
     * Android 8-9: the app's own external Movies folder (no storage permission either),
     * then a media scan so it shows up in galleries.
     * Returns the content Uri and a human-readable location.
     */
    fun saveToMovies(ctx: Context, src: File, displayName: String): Pair<Uri, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$MOVIES_SUBDIR")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: throw IOException("Could not create the output file")
            try {
                val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open the output file")
                out.use { o -> src.inputStream().use { it.copyTo(o, 1 shl 16) } }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return uri to "Movies/$MOVIES_SUBDIR"
        }
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
        val dir = File(base, MOVIES_SUBDIR).apply { mkdirs() }
        var target = File(dir, displayName)
        var n = 1
        while (target.exists()) target = File(dir, displayName.removeSuffix(".mp4") + "_${n++}.mp4")
        src.copyTo(target, overwrite = false)
        MediaScannerConnection.scanFile(ctx, arrayOf(target.path), arrayOf("video/mp4"), null)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", target)
        return uri to "Android/data/${ctx.packageName}/files/Movies/$MOVIES_SUBDIR"
    }

    sealed interface DeleteOutcome {
        data object Deleted : DeleteOutcome
        data class NeedsConfirm(val sender: IntentSender) : DeleteOutcome
        data object Failed : DeleteOutcome
    }

    /**
     * Deleting someone else's file is only possible when the system allows it. Tries, in order:
     * SAF delete, ContentResolver delete (with the system confirmation dialog when required),
     * MediaStore delete request. Photo-picker items often cannot be deleted by apps; then the
     * caller tells the user to delete the original in their gallery.
     */
    fun deleteOriginal(ctx: Context, uri: Uri): DeleteOutcome {
        val resolver = ctx.contentResolver
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri) && DocumentsContract.deleteDocument(resolver, uri)) {
                return DeleteOutcome.Deleted
            }
        } catch (_: Exception) {
        }
        try {
            if (resolver.delete(uri, null, null) > 0) return DeleteOutcome.Deleted
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                return DeleteOutcome.NeedsConfirm(e.userAction.actionIntent.intentSender)
            }
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
            try {
                return DeleteOutcome.NeedsConfirm(MediaStore.createDeleteRequest(resolver, listOf(uri)).intentSender)
            } catch (_: Exception) {
            }
        }
        return DeleteOutcome.Failed
    }
}

package ru.whisperrig.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import ru.whisperrig.data.OC_MAX_ATTACHMENT_BYTES
import ru.whisperrig.data.OcAttachmentDraft
import ru.whisperrig.data.OcAttachmentError
import ru.whisperrig.data.ocMimeFor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

internal const val CAMERA_CACHE_DIR = "opencode"
private const val CAMERA_CACHE_PREFIX = "photo-"
private const val CAMERA_CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1000L

sealed interface OcAttachmentReadResult {
    data class Success(val draft: OcAttachmentDraft) : OcAttachmentReadResult
    data class Failure(val error: OcAttachmentError) : OcAttachmentReadResult
}

private sealed interface ReadOutcome {
    data class Ok(val bytes: ByteArray) : ReadOutcome
    data object TooLarge : ReadOutcome
    data object Failed : ReadOutcome
}

/** Читает файл из content:// в base64 с теми же лимитами, что проверяет backend. */
fun readOcAttachment(
    context: Context,
    uri: Uri,
    fallbackName: String? = null,
): OcAttachmentReadResult {
    val resolver = context.contentResolver
    val name = (queryDisplayName(resolver, uri) ?: fallbackName ?: uri.lastPathSegment)
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "файл"
    val mime = ocMimeFor(name, runCatching { resolver.getType(uri) }.getOrNull())
    val outcome = readBytes(resolver, uri, OC_MAX_ATTACHMENT_BYTES)
    return when (outcome) {
        ReadOutcome.Failed -> OcAttachmentReadResult.Failure(OcAttachmentError.Unreadable(name))
        ReadOutcome.TooLarge -> OcAttachmentReadResult.Failure(OcAttachmentError.TooLarge(name))
        is ReadOutcome.Ok -> {
            if (outcome.bytes.isEmpty()) {
                OcAttachmentReadResult.Failure(OcAttachmentError.Empty(name))
            } else {
                OcAttachmentReadResult.Success(
                    OcAttachmentDraft(
                        name = name,
                        mime = mime,
                        size = outcome.bytes.size.toLong(),
                        data = Base64.encodeToString(outcome.bytes, Base64.NO_WRAP),
                    ),
                )
            }
        }
    }
}

/** Убирает старые снимки `photo-*.jpg` из `cache/opencode`, оставшиеся после гибели процесса. */
fun cleanupOcCameraCache(
    context: Context,
    nowMillis: Long = System.currentTimeMillis(),
    maxAgeMillis: Long = CAMERA_CACHE_MAX_AGE_MS,
) {
    cleanupOcCameraDir(File(context.cacheDir, CAMERA_CACHE_DIR), nowMillis, maxAgeMillis)
}

internal fun cleanupOcCameraDir(dir: File, nowMillis: Long, maxAgeMillis: Long) {
    val files = dir.listFiles() ?: return
    files.forEach { file ->
        if (!file.isFile) return@forEach
        if (!file.name.startsWith(CAMERA_CACHE_PREFIX) || !file.name.endsWith(".jpg")) return@forEach
        if (nowMillis - file.lastModified() > maxAgeMillis) {
            file.delete()
        }
    }
}

private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index < 0) return@use null
        cursor.getString(index)?.trim()?.takeIf { it.isNotEmpty() }
    }
}.getOrNull()

private fun readBytes(resolver: ContentResolver, uri: Uri, limit: Long): ReadOutcome {
    val stream: InputStream = try {
        resolver.openInputStream(uri) ?: return ReadOutcome.Failed
    } catch (e: IOException) {
        return ReadOutcome.Failed
    } catch (e: SecurityException) {
        return ReadOutcome.Failed
    }
    return try {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > limit) return ReadOutcome.TooLarge
                out.write(buffer, 0, read)
            }
            ReadOutcome.Ok(out.toByteArray())
        }
    } catch (e: IOException) {
        ReadOutcome.Failed
    } catch (e: SecurityException) {
        ReadOutcome.Failed
    }
}

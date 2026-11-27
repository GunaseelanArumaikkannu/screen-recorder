package com.guna.screenrecorder.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Recording(
    val uri: Uri,
    val name: String,
    val addedAtMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
)

/** Recordings live in Movies/ScreenRecorder, so they also show in the Gallery. */
object Recordings {
    const val FOLDER = "Movies/ScreenRecorder"

    /** This app's recordings, newest first. */
    fun load(context: Context): List<Recording> {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val columns = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
        )
        val result = mutableListOf<Recording>()
        context.contentResolver.query(
            collection,
            columns,
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("$FOLDER/%"),
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val name = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val added = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val duration = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val size = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            while (cursor.moveToNext()) {
                result += Recording(
                    uri = ContentUris.withAppendedId(collection, cursor.getLong(id)),
                    name = cursor.getString(name) ?: "",
                    addedAtMs = cursor.getLong(added) * 1000,
                    durationMs = cursor.getLong(duration),
                    sizeBytes = cursor.getLong(size),
                )
            }
        }
        return result
    }

    /**
     * Deletes [uri]. Returns an IntentSender when Android has to ask the user
     * first (e.g. after a reinstall the app no longer owns its old recordings).
     */
    fun delete(context: Context, uri: Uri): IntentSender? = try {
        context.contentResolver.delete(uri, null, null)
        null
    } catch (e: SecurityException) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender
            e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
            else -> throw e
        }
    }
}

/** A new MP4 in Movies/ScreenRecorder, hidden from other apps until [finish]. */
class OutputFile private constructor(
    private val context: Context,
    val uri: Uri,
    val descriptor: ParcelFileDescriptor,
) {
    /** Publishes the file if [keep], otherwise deletes it. Returns the published uri. */
    fun finish(keep: Boolean): Uri? {
        runCatching { descriptor.close() }
        val resolver = context.contentResolver
        return if (keep) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            uri
        } else {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    companion object {
        fun create(context: Context): OutputFile {
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "Screen_$stamp.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Recordings.FOLDER)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: error("Couldn't create the video file")
            val descriptor = try {
                resolver.openFileDescriptor(uri, "rw") ?: error("Couldn't open the video file")
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return OutputFile(context.applicationContext, uri, descriptor)
        }
    }
}

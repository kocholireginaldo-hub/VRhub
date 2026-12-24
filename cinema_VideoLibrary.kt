package com.vrhub.proto

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.Size

class VideoItem(val uri: Uri, val title: String, val durationMs: Long)

/** Lista os vídeos do aparelho (MediaStore) e carrega miniaturas. Chamar fora da thread principal. */
object VideoLibrary {

    private const val TAG = "VideoLibrary"

    fun query(context: Context, limit: Int = 200): List<VideoItem> {
        val out = ArrayList<VideoItem>()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION
        )
        try {
            context.contentResolver.query(
                collection, projection, null, null,
                MediaStore.Video.Media.DATE_ADDED + " DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (c.moveToNext() && out.size < limit) {
                    val name = (c.getString(nameCol) ?: "Vídeo").substringBeforeLast('.')
                    out.add(
                        VideoItem(
                            ContentUris.withAppendedId(collection, c.getLong(idCol)),
                            name,
                            c.getLong(durCol)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao listar vídeos", e)
        }
        return out
    }

    fun thumbnail(context: Context, uri: Uri): Bitmap? {
        if (uri.scheme == "app") return AppLibrary.icon(context, uri.schemeSpecificPart)
        if (uri.scheme == "add") return null
        return try {
            context.contentResolver.loadThumbnail(uri, Size(480, 270), null)
        } catch (e: Exception) {
            Log.w(TAG, "Sem miniatura para $uri", e)
            null
        }
    }
}

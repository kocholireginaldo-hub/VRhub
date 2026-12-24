package com.vrhub.proto

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/** Pastas de vídeo escolhidas pelo usuário. */
object AppLibrary {

    private const val TAG = "AppLibrary"
    private const val PREFS = "vrhub_library"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun saved(c: Context, key: String): Set<String> = prefs(c).getStringSet(key, emptySet()) ?: emptySet()

    fun hasFolders(c: Context) = saved(c, "folders").isNotEmpty()

    /** Lista as pastas adicionadas (tocar remove) e permite adicionar outra. */
    fun manageFolders(activity: Activity, requestCode: Int, onDone: () -> Unit) {
        val folders = saved(activity, "folders").toList()
        val names = folders.map { "Remover: " + DocumentsContract.getTreeDocumentId(Uri.parse(it)) }
        AlertDialog.Builder(activity)
            .setTitle("Pastas de vídeos")
            .setItems(names.toTypedArray()) { _, i ->
                prefs(activity).edit().putStringSet("folders", folders.toSet() - folders[i]).apply()
                onDone()
            }
            .setPositiveButton("Adicionar pasta") { _, _ ->
                activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), requestCode)
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    fun addFolder(c: Context, uri: Uri) {
        try {
            c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs(c).edit().putStringSet("folders", saved(c, "folders") + uri.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Não foi possível guardar a pasta $uri", e)
        }
    }

    /** Vídeos das pastas adicionadas, incluindo subpastas. Chamar fora da thread principal. */
    fun folderVideos(c: Context): List<VideoItem> {
        val out = ArrayList<VideoItem>()
        for (folder in saved(c, "folders")) {
            try {
                val tree = Uri.parse(folder)
                scan(c, tree, DocumentsContract.getTreeDocumentId(tree), 0, out)
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao ler a pasta $folder", e)
            }
        }
        return out
    }

    private fun scan(c: Context, tree: Uri, docId: String, depth: Int, out: MutableList<VideoItem>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        c.contentResolver.query(children, columns, null, null, null)?.use { cur ->
            while (cur.moveToNext() && out.size < 300) {
                val id = cur.getString(0)
                val mime = cur.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (depth < 4) scan(c, tree, id, depth + 1, out)
                } else if (mime.startsWith("video/")) {
                    val name = (cur.getString(1) ?: "Vídeo").substringBeforeLast('.')
                    out.add(VideoItem(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, 0L))
                }
            }
        }
    }
}

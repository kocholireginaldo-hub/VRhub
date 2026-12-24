package com.vrhub.proto

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView

/** Atalhos de apps (jogos e streaming) e pastas de vídeo escolhidos pelo usuário. */
object AppLibrary {

    const val TAB_CINEMA = 0
    const val TAB_GAMES = 1
    private const val TAG = "AppLibrary"
    private const val PREFS = "vrhub_library"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(tab: Int) = if (tab == TAB_GAMES) "games" else "streams"
    private fun saved(c: Context, key: String): Set<String> = prefs(c).getStringSet(key, emptySet()) ?: emptySet()

    /** Itens fixos da grade: os apps da aba e o botão "+". */
    fun shortcuts(c: Context, tab: Int): List<VideoItem> {
        val pm = c.packageManager
        val apps = saved(c, key(tab)).mapNotNull { pkg ->
            try {
                val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                VideoItem(Uri.parse("app:$pkg"), label, 0L)
            } catch (e: Exception) {
                Log.w(TAG, "App não encontrado: $pkg", e)
                null
            }
        }.sortedBy { it.title.lowercase() }
        val add = if (tab == TAB_GAMES) "Adicionar jogos" else "Adicionar streaming"
        return apps + VideoItem(Uri.parse("add:$tab"), add, 0L)
    }

    fun icon(c: Context, pkg: String): Bitmap? = try {
        val drawable = c.packageManager.getApplicationIcon(pkg)
        val bmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, 192, 192)
        drawable.draw(Canvas(bmp))
        bmp
    } catch (e: Exception) {
        Log.w(TAG, "Sem ícone para $pkg", e)
        null
    }

    fun chooseApps(activity: Activity, tab: Int, onDone: () -> Unit) {
        val pm = activity.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != activity.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        val selected = saved(activity, key(tab)).toMutableSet()
        val title = TextView(activity).apply {
            text = if (tab == TAB_GAMES) {
                "Adicione seus jogos"
            } else {
                "Adicione seus aplicativos de streaming\nAlguns apps bloqueiam a captura e ficam com a tela preta."
            }
            textSize = 16f
            setPadding(48, 32, 48, 16)
        }
        AlertDialog.Builder(activity)
            .setCustomTitle(title)
            .setView(appList(activity, apps, selected))
            .setPositiveButton("Salvar") { _, _ ->
                prefs(activity).edit().putStringSet(key(tab), selected).apply()
                onDone()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Lista de apps com ícone e caixa de marcação. */
    private fun appList(activity: Activity, apps: List<Pair<String, String>>, selected: MutableSet<String>): ListView {
        val size = (36 * activity.resources.displayMetrics.density).toInt()
        val icons = HashMap<String, Drawable?>()
        val adapter = object : ArrayAdapter<String>(
            activity, android.R.layout.simple_list_item_multiple_choice, apps.map { it.second }
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val pkg = apps[position].first
                val icon = icons.getOrPut(pkg) {
                    try {
                        activity.packageManager.getApplicationIcon(pkg).apply { setBounds(0, 0, size, size) }
                    } catch (e: Exception) {
                        Log.w(TAG, "Sem ícone para $pkg", e)
                        null
                    }
                }
                row.setCompoundDrawables(icon, null, null, null)
                row.compoundDrawablePadding = size / 3
                return row
            }
        }
        return ListView(activity).apply {
            this.adapter = adapter
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            apps.forEachIndexed { i, app -> setItemChecked(i, app.first in selected) }
            setOnItemClickListener { _, _, i, _ ->
                if (isItemChecked(i)) selected.add(apps[i].first) else selected.remove(apps[i].first)
            }
        }
    }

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

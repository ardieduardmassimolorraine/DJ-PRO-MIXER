package com.ardi.djbasic

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.app.AlertDialog
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.BaseAdapter
import androidx.core.widget.doAfterTextChanged
import com.ardi.djbasic.audio.Analyzer
import com.ardi.djbasic.databinding.ItemTrackBinding
import com.ardi.djbasic.databinding.ViewLibraryBinding
import java.util.Locale

class Track(
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    var bpm: Float,
)

/** Full-screen track list: search, BPM column, load to deck A or B, and background BPM analysis. */
class LibraryController(
    private val context: Context,
    private val ui: ViewLibraryBinding,
    private val onLoad: (deck: Int, track: Track) -> Unit,
    private val onFiles: () -> Unit,
    private val needPermission: () -> Unit,
    private val onAddFolder: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var all: List<Track> = emptyList()
    private var shown: List<Track> = emptyList()
    private var analyzing = false
    private var analyzeDone = 0
    private var analyzeTotal = 0
    private var target: Int? = null
    private var source = Prefs.libSource
    private var scanToken = 0

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val b: ItemTrackBinding
            val v: View
            if (convertView == null) {
                b = ItemTrackBinding.inflate(LayoutInflater.from(context), parent, false)
                v = b.root
                v.tag = b
            } else {
                v = convertView
                b = convertView.tag as ItemTrackBinding
            }
            val t = shown[position]
            b.trackTitle.text = t.title
            b.trackArtist.text = t.artist
            b.trackBpm.text = when {
                t.bpm > 0f -> String.format(Locale.US, "%.1f", t.bpm)
                t.bpm < 0f -> "-"
                else -> ""
            }
            val s = t.durationMs / 1000
            b.trackTime.text = if (t.durationMs <= 0L) "" else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
            val vis = if (target == null) View.VISIBLE else View.GONE
            b.toA.visibility = vis
            b.toB.visibility = vis
            b.toA.setOnClickListener { onLoad(0, t) }
            b.toB.setOnClickListener { onLoad(1, t) }
            return v
        }
    }

    init {
        ui.list.adapter = adapter
        ui.search.doAfterTextChanged { applyFilter() }
        ui.btnClose.setOnClickListener { hide() }
        ui.btnFiles.setOnClickListener { onFiles() }
        ui.btnAnalyze.setOnClickListener { toggleAnalyze() }
        ui.list.setOnItemClickListener { _, _, pos, _ ->
            val t = target
            if (t != null && pos in shown.indices) onLoad(t, shown[pos])
        }
        if (source != "all" && source !in Prefs.folders) source = "all"
        renderTabs()
    }

    val isVisible: Boolean get() = ui.root.visibility == View.VISIBLE

    /** [deck] = 0/1 loads a tapped song straight into that deck; null shows the A / B buttons. */
    fun show(deck: Int? = null) {
        target = deck
        ui.libTitle.text = when (deck) {
            0 -> "LOAD TO DECK A"
            1 -> "LOAD TO DECK B"
            else -> "LIBRARY"
        }
        ui.root.visibility = View.VISIBLE
        renderTabs()
        if (all.isEmpty()) {
            refresh()
        } else {
            all.forEach { if (it.bpm == 0f) it.bpm = Analyzer.cachedBpm(context, it.uri) }
            adapter.notifyDataSetChanged()
        }
    }

    // ---- folder tabs ------------------------------------------------------------------------------

    private fun folderLabel(tree: String): String {
        return try {
            val id = DocumentsContract.getTreeDocumentId(Uri.parse(tree))
            val path = id.substringAfter(':', id)
            path.trimEnd('/').substringAfterLast('/').ifEmpty { "Storage" }
        } catch (e: Exception) {
            "Folder"
        }
    }

    private fun addTab(label: String, key: String, isAdd: Boolean = false) {
        val b = LayoutInflater.from(context).inflate(R.layout.item_tab, ui.tabs, false) as Button
        b.text = label
        b.isAllCaps = false
        if (isAdd) {
            b.setOnClickListener { onAddFolder() }
        } else {
            Ui.style(b, key == source, context.getColor(R.color.deck_a))
            b.setOnClickListener { selectSource(key) }
            if (key != "all") {
                b.setOnLongClickListener {
                    AlertDialog.Builder(context)
                        .setTitle("Remove folder?")
                        .setMessage(label)
                        .setPositiveButton("Remove") { _, _ -> removeFolder(key) }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            }
        }
        ui.tabs.addView(b)
    }

    private fun renderTabs() {
        ui.tabs.removeAllViews()
        addTab("ALL MUSIC", "all")
        for (f in Prefs.folders) addTab(folderLabel(f), f)
        addTab("+ FOLDER", "", true)
    }

    private fun selectSource(key: String) {
        if (key == source && all.isNotEmpty()) return
        source = key
        Prefs.libSource = key
        all = emptyList()
        applyFilter()
        renderTabs()
        refresh()
    }

    /** A folder was just picked and its access saved. */
    fun addFolder(uri: Uri) {
        val key = uri.toString()
        val list = Prefs.folders.toMutableList()
        if (key !in list) list.add(key)
        Prefs.folders = list
        selectSource(key)
    }

    private fun removeFolder(key: String) {
        Prefs.folders = Prefs.folders.filter { it != key }
        try {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(key), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // already gone
        }
        if (source == key) {
            selectSource("all")
        } else {
            renderTabs()
        }
    }

    fun hide() {
        ui.root.visibility = View.GONE
    }

    fun refresh() {
        if (source != "all") {
            scanFolder(source)
            return
        }
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            ui.status.text = "Allow access to your music, or use FILES... to pick songs by hand."
            needPermission()
            return
        }
        ui.status.text = "Loading tracks..."
        val token = ++scanToken
        Thread {
            val list = ArrayList<Track>()
            var denied = false
            try {
                val proj = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                )
                val sel = MediaStore.Audio.Media.DURATION + " > 30000"
                val order = MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC"
                context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, null, order)
                    ?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getLong(0)
                            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                            val artist = c.getString(2) ?: ""
                            list.add(
                                Track(
                                    uri,
                                    c.getString(1) ?: "Unknown",
                                    if (artist == "<unknown>") "" else artist,
                                    c.getLong(3),
                                    Analyzer.cachedBpm(context, uri),
                                ),
                            )
                        }
                    }
            } catch (e: SecurityException) {
                denied = true
            } catch (e: Exception) {
                // show an empty list
            }
            main.post {
                if (token != scanToken) return@post
                all = list
                applyFilter()
                if (denied) {
                    ui.status.text = "Allow access to your music, or use FILES... to pick songs by hand."
                    needPermission()
                } else {
                    ui.status.text = list.size.toString() + " tracks"
                }
            }
        }.start()
    }

    private val audioExt = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "wma", "aif", "aiff", "mp4")

    private fun scanFolder(tree: String) {
        ui.status.text = "Scanning folder..."
        val token = ++scanToken
        Thread {
            val list = ArrayList<Track>()
            try {
                val root = Uri.parse(tree)
                val rootId = DocumentsContract.getTreeDocumentId(root)
                val stack = ArrayList<String>()
                stack.add(rootId)
                var guard = 0
                while (stack.isNotEmpty() && guard++ < 4000 && list.size < 20000) {
                    if (token != scanToken) return@Thread
                    val dirId = stack.removeAt(stack.size - 1)
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, dirId)
                    val proj = arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                    )
                    context.contentResolver.query(children, proj, null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0) ?: continue
                            val name = c.getString(1) ?: continue
                            val mime = c.getString(2) ?: ""
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                stack.add(id)
                            } else {
                                val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                                if (mime.startsWith("audio/") || ext in audioExt) {
                                    val uri = DocumentsContract.buildDocumentUriUsingTree(root, id)
                                    list.add(Track(uri, name.substringBeforeLast('.'), "", 0L, Analyzer.cachedBpm(context, uri)))
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // show what was found
            }
            list.sortBy { it.title.lowercase(Locale.getDefault()) }
            main.post {
                if (token != scanToken) return@post
                all = list
                applyFilter()
                ui.status.text = list.size.toString() + " tracks in " + folderLabel(tree)
            }
        }.start()
    }

    private fun applyFilter() {
        val q = ui.search.text.toString().trim().lowercase(Locale.getDefault())
        shown = if (q.isEmpty()) {
            all
        } else {
            all.filter { it.title.lowercase(Locale.getDefault()).contains(q) || it.artist.lowercase(Locale.getDefault()).contains(q) }
        }
        adapter.notifyDataSetChanged()
    }

    private fun toggleAnalyze() {
        if (analyzing) {
            Analyzer.cancelBatch = true
            analyzing = false
            ui.btnAnalyze.text = "ANALYZE ALL"
            ui.status.text = "Analysis stopped"
            return
        }
        val todo = all.filter { it.bpm == 0f }
        if (todo.isEmpty()) {
            ui.status.text = "Every track already has a BPM"
            return
        }
        Analyzer.cancelBatch = false
        analyzing = true
        analyzeDone = 0
        analyzeTotal = todo.size
        ui.btnAnalyze.text = "STOP"
        ui.status.text = "Analyzing 0/" + analyzeTotal
        for (t in todo) {
            Analyzer.analyze(context, t.uri, true) { info ->
                if (analyzing) {
                    t.bpm = info?.bpm?.takeIf { it > 0f } ?: -1f
                    analyzeDone++
                    ui.status.text = "Analyzing " + analyzeDone + "/" + analyzeTotal
                    adapter.notifyDataSetChanged()
                    if (analyzeDone >= analyzeTotal) {
                        analyzing = false
                        ui.btnAnalyze.text = "ANALYZE ALL"
                        ui.status.text = "Done - " + analyzeTotal + " tracks analyzed"
                    }
                }
            }
        }
    }

    /** Called when a deck finished analysing a track so the list shows its BPM. */
    fun updateBpm(uri: Uri, bpm: Float) {
        all.firstOrNull { it.uri == uri }?.bpm = bpm
        adapter.notifyDataSetChanged()
    }
}

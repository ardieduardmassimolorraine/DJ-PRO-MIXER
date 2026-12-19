package com.ardi.djbasic

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
) {
    private val main = Handler(Looper.getMainLooper())
    private var all: List<Track> = emptyList()
    private var shown: List<Track> = emptyList()
    private var analyzing = false
    private var analyzeDone = 0
    private var analyzeTotal = 0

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
            b.trackTime.text = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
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
    }

    val isVisible: Boolean get() = ui.root.visibility == View.VISIBLE

    fun show() {
        ui.root.visibility = View.VISIBLE
        if (all.isEmpty()) {
            refresh()
        } else {
            all.forEach { if (it.bpm == 0f) it.bpm = Analyzer.cachedBpm(context, it.uri) }
            adapter.notifyDataSetChanged()
        }
    }

    fun hide() {
        ui.root.visibility = View.GONE
    }

    fun refresh() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            ui.status.text = "Allow access to your music, or use FILES... to pick songs by hand."
            needPermission()
            return
        }
        ui.status.text = "Loading tracks..."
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

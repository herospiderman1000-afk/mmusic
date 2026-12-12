package com.mihir.mmusic

import android.Manifest
import android.content.ContentUris
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

data class Song(val id: Long, val title: String, val artist: String, val uri: Uri)

class MainActivity : AppCompatActivity() {

    private val allSongs = ArrayList<Song>()
    private val shown = ArrayList<Song>()
    private var queue: List<Song> = emptyList()
    private var qIndex = -1
    private var showFavs = false
    private var player: MediaPlayer? = null
    private var equalizer: Equalizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val favs = HashSet<String>()
    private var userSeeking = false

    private lateinit var prefs: SharedPreferences
    private lateinit var adapter: SongAdapter
    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var seek: SeekBar
    private lateinit var timeText: TextView
    private lateinit var btnPlay: TextView
    private lateinit var btnFav: TextView
    private lateinit var tabAll: TextView
    private lateinit var tabFav: TextView

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                loadSongs()
            } else {
                emptyText.text = "Songs dekhne ke liye audio permission allow karo."
                emptyText.visibility = View.VISIBLE
            }
        }

    private val ticker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && !userSeeking) {
                try {
                    seek.progress = p.currentPosition
                    timeText.text = "${fmt(p.currentPosition)} / ${fmt(p.duration)}"
                } catch (e: Exception) {
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        listView = findViewById(R.id.songList)
        emptyText = findViewById(R.id.emptyText)
        nowTitle = findViewById(R.id.nowTitle)
        nowArtist = findViewById(R.id.nowArtist)
        seek = findViewById(R.id.seekBar)
        timeText = findViewById(R.id.timeText)
        btnPlay = findViewById(R.id.btnPlay)
        btnFav = findViewById(R.id.btnFav)
        tabAll = findViewById(R.id.tabAll)
        tabFav = findViewById(R.id.tabFav)

        prefs = getSharedPreferences("mmusic", MODE_PRIVATE)
        favs.addAll(prefs.getStringSet("favs", emptySet()) ?: emptySet())

        adapter = SongAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            queue = ArrayList(shown)
            qIndex = pos
            startSong(queue[pos])
        }

        tabAll.setOnClickListener { showFavs = false; applyFilter() }
        tabFav.setOnClickListener { showFavs = true; applyFilter() }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<TextView>(R.id.btnNext).setOnClickListener { next() }
        findViewById<TextView>(R.id.btnPrev).setOnClickListener { prev() }
        findViewById<TextView>(R.id.btnEq).setOnClickListener { showEqualizer() }
        btnFav.setOnClickListener {
            val s = queue.getOrNull(qIndex)
            if (s != null) toggleFav(s)
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val d = player?.duration ?: 0
                    timeText.text = "${fmt(progress)} / ${fmt(d)}"
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                player?.seekTo(sb.progress)
            }
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })

        applyFilter()
        handler.post(ticker)
        ensurePermission()
    }

    private fun ensurePermission() {
        val perm = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.READ_MEDIA_AUDIO
        else
            Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            loadSongs()
        } else {
            permLauncher.launch(perm)
        }
    }

    private fun loadSongs() {
        Thread {
            val list = ArrayList<Song>()
            val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA
            )
            val sel = "${MediaStore.Audio.Media.DURATION} >= 30000"
            try {
                contentResolver.query(
                    collection, proj, sel, null,
                    "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
                )?.use { c ->
                    val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    while (c.moveToNext()) {
                        val id = c.getLong(iId)
                        val path = (c.getString(iData) ?: "").lowercase()
                        val ttl = (c.getString(iTitle) ?: "").lowercase()
                        if (path.contains("call") || path.contains("record") ||
                            path.contains("voice") || ttl.contains("call")
                        ) continue
                        val artist = c.getString(iArtist) ?: ""
                        list.add(
                            Song(
                                id,
                                c.getString(iTitle) ?: "Unknown",
                                if (artist.isEmpty() || artist == "<unknown>") "Unknown artist" else artist,
                                ContentUris.withAppendedId(collection, id)
                            )
                        )
                    }
                }
            } catch (e: Exception) {
            }
            runOnUiThread {
                allSongs.clear()
                allSongs.addAll(list)
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        shown.clear()
        if (showFavs) shown.addAll(allSongs.filter { favs.contains(it.id.toString()) })
        else shown.addAll(allSongs)
        adapter.notifyDataSetChanged()

        tabAll.setTextColor(if (!showFavs) Color.parseColor("#9C6BFF") else Color.parseColor("#B8A6E0"))
        tabFav.setTextColor(if (showFavs) Color.parseColor("#9C6BFF") else Color.parseColor("#B8A6E0"))

        if (shown.isEmpty()) {
            emptyText.text = if (showFavs)
                "Abhi koi favourite nahi hai. Song ke saath ♡ dabao."
            else
                "Koi song nahi mila. Phone ke Music ya Download folder me audio files daalo."
            emptyText.visibility = View.VISIBLE
        } else {
            emptyText.visibility = View.GONE
        }
    }

    private fun toggleFav(song: Song) {
        val key = song.id.toString()
        if (!favs.remove(key)) favs.add(key)
        prefs.edit().putStringSet("favs", HashSet(favs)).apply()
        applyFilter()
        updateFavButton()
    }

    private fun updateFavButton() {
        val s = queue.getOrNull(qIndex)
        btnFav.text = if (s != null && favs.contains(s.id.toString())) "♥" else "♡"
    }

    private fun startSong(song: Song) {
        releasePlayer()
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mp.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(applicationContext, song.uri)
            mp.setOnCompletionListener { next() }
            mp.setOnErrorListener { _, _, _ ->
                Toast.makeText(this, "Ye song play nahi ho paya", Toast.LENGTH_SHORT).show()
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            try {
                equalizer = Equalizer(0, mp.audioSessionId).also { it.setEnabled(true) }
            } catch (e: Exception) {
                equalizer = null
            }
            seek.max = mp.duration
            seek.progress = 0
            nowTitle.text = song.title
            nowArtist.text = song.artist
            btnPlay.text = "⏸"
            updateFavButton()
            adapter.notifyDataSetChanged()
        } catch (e: Exception) {
            player = null
            Toast.makeText(this, "Ye song play nahi ho paya", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlay() {
        val p = player
        if (p != null) {
            if (p.isPlaying) {
                p.pause()
                btnPlay.text = "▶"
            } else {
                p.start()
                btnPlay.text = "⏸"
            }
        } else if (shown.isNotEmpty()) {
            queue = ArrayList(shown)
            qIndex = 0
            startSong(queue[0])
        }
    }

    private fun next() {
        if (queue.isEmpty()) return
        qIndex = (qIndex + 1) % queue.size
        startSong(queue[qIndex])
    }

    private fun prev() {
        if (queue.isEmpty()) return
        val p = player
        if (p != null && p.currentPosition > 3000) {
            p.seekTo(0)
            return
        }
        qIndex = (qIndex - 1 + queue.size) % queue.size
        startSong(queue[qIndex])
    }

    private fun showEqualizer() {
        val eq = equalizer
        if (eq == null) {
            Toast.makeText(this, "Pehle koi song play karo (EQ is device par na ho to available nahi)", Toast.LENGTH_LONG).show()
            return
        }
        val range = eq.bandLevelRange
        val minL = range[0].toInt()
        val maxL = range[1].toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(40, 20, 40, 10)
        for (b in 0 until eq.numberOfBands.toInt()) {
            val band = b.toShort()
            val label = TextView(this)
            label.text = "${eq.getCenterFreq(band) / 1000} Hz"
            box.addView(label)
            val sb = SeekBar(this)
            sb.max = maxL - minL
            sb.progress = eq.getBandLevel(band).toInt() - minL
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        try {
                            eq.setBandLevel(band, (progress + minL).toShort())
                        } catch (e: Exception) {
                        }
                    }
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            box.addView(sb)
        }
        AlertDialog.Builder(this)
            .setTitle("Equalizer")
            .setView(box)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun releasePlayer() {
        try {
            equalizer?.release()
        } catch (e: Exception) {
        }
        equalizer = null
        try {
            player?.release()
        } catch (e: Exception) {
        }
        player = null
    }

    private fun fmt(ms: Int): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    inner class SongAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView
                ?: LayoutInflater.from(parent.context).inflate(R.layout.item_song, parent, false)
            val s = shown[position]
            val title = v.findViewById<TextView>(R.id.songTitle)
            title.text = s.title
            val playing = player != null && queue.getOrNull(qIndex)?.id == s.id
            title.setTextColor(if (playing) Color.parseColor("#9C6BFF") else Color.WHITE)
            v.findViewById<TextView>(R.id.songArtist).text = s.artist
            val heart = v.findViewById<TextView>(R.id.songHeart)
            heart.text = if (favs.contains(s.id.toString())) "♥" else "♡"
            heart.setOnClickListener { toggleFav(s) }
            return v
        }
    }
}

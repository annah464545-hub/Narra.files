package com.narra.files

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

class AudioPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var titleView: TextView
    private lateinit var timeView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playButton: Button
    private var files: List<File> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var seeking = false

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && !seeking) {
                val dur = p.duration
                if (dur > 0) {
                    seekBar.max = dur.toInt()
                    seekBar.progress = p.currentPosition.toInt()
                    timeView.text = "${format(p.currentPosition)} / ${format(dur)}"
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(this, start) { Util.isAudio(it) }
        val startIndex = savedInstanceState?.getInt("index")
            ?: files.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)
        val startPosition = savedInstanceState?.getLong("position") ?: 0L
        val startPlaying = savedInstanceState?.getBoolean("playing") ?: true

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        // 横向きや大きな文字でも操作部に届くようスクロール可能にする
        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(root, android.widget.FrameLayout.LayoutParams(-1, -2))
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            scroll.setPadding(dp(24) + bars.left, dp(24) + bars.top, dp(24) + bars.right, dp(24) + bars.bottom)
            insets
        }
        val disc = TextView(this).apply {
            text = "♪"
            textSize = 72f
            gravity = Gravity.CENTER
            setTextColor(0xFF1565C0.toInt())
        }
        root.addView(disc, LinearLayout.LayoutParams(-1, -2))
        titleView = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            maxLines = 2
        }
        root.addView(titleView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        seekBar = SeekBar(this)
        root.addView(seekBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        timeView = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.GRAY)
            text = "0:00 / 0:00"
        }
        root.addView(timeView, LinearLayout.LayoutParams(-1, -2))
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val prev = Button(this).apply { text = "⏮ 前へ" }
        playButton = Button(this).apply { text = "⏸ 一時停止" }
        val next = Button(this).apply { text = "次へ ⏭" }
        controls.addView(prev)
        controls.addView(playButton)
        controls.addView(next)
        root.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        val sub = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        sub.addView(Button(this).apply {
            text = "共有"
            setOnClickListener { currentFile()?.let { ViewerUtil.share(this@AudioPlayerActivity, it) } }
        })
        sub.addView(Button(this).apply {
            text = "他アプリで開く"
            setOnClickListener { currentFile()?.let { ViewerUtil.openWithOther(this@AudioPlayerActivity, it) } }
        })
        root.addView(sub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        setContentView(scroll)

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        exo.setMediaItems(files.map { MediaItem.fromUri(Uri.fromFile(it)) }, startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0)), startPosition)
        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { updateTitle() }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayButton()
            }
            override fun onPlayerError(error: PlaybackException) {
                val name = currentFile()?.name ?: ""
                Toast.makeText(this@AudioPlayerActivity, "再生できませんでした: $name", Toast.LENGTH_LONG).show()
            }
        })
        exo.prepare()
        exo.playWhenReady = startPlaying
        updateTitle()

        playButton.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
        }
        prev.setOnClickListener { player?.seekToPreviousMediaItem() }
        next.setOnClickListener { player?.seekToNextMediaItem() }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                seeking = false
                player?.seekTo(sb?.progress?.toLong() ?: 0L)
            }
        })
        handler.post(tick)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun updatePlayButton() {
        playButton.text = if (player?.isPlaying == true) "⏸ 一時停止" else "▶ 再生"
    }

    override fun onResume() {
        super.onResume()
        // 戻ってきたときに表示が実際の再生状態とずれないよう合わせ直す
        if (::playButton.isInitialized) updatePlayButton()
    }

    private fun currentFile(): File? {
        val i = player?.currentMediaItemIndex ?: return null
        return files.getOrNull(i)
    }

    private fun updateTitle() {
        val i = player?.currentMediaItemIndex ?: 0
        if (i in files.indices) titleView.text = "${files[i].name}\n(${i + 1}/${files.size})"
    }

    private fun format(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let {
            outState.putInt("index", it.currentMediaItemIndex)
            outState.putLong("position", it.currentPosition)
            outState.putBoolean("playing", it.playWhenReady)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        player?.release()
        player = null
        super.onDestroy()
    }
}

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
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private var files: List<File> = emptyList()
    private var index = 0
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
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            scroll.setPadding(dp(24) + maxOf(bars.left, cut.left), dp(24) + maxOf(bars.top, cut.top), dp(24) + maxOf(bars.right, cut.right), dp(24) + maxOf(bars.bottom, cut.bottom))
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
        prevButton = Button(this).apply { text = "⏮ 前へ" }
        playButton = Button(this).apply { text = "⏸ 一時停止" }
        nextButton = Button(this).apply { text = "次へ ⏭" }
        controls.addView(prevButton)
        controls.addView(playButton)
        controls.addView(nextButton)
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
        ViewerUtil.applyImmersive(this)

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        index = startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0))
        playCurrent(startPosition)
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                // 終了時は勝手に次へ進まない（設定で自動送りを有効にした場合のみ進む）
                if (playbackState == Player.STATE_ENDED) {
                    if (Prefs(this@AudioPlayerActivity).autoAdvance) move(1) else updatePlayButton()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayButton()
            }
            override fun onPlayerError(error: PlaybackException) {
                val name = currentFile()?.name ?: ""
                Toast.makeText(this@AudioPlayerActivity, "再生できませんでした: $name", Toast.LENGTH_LONG).show()
            }
        })
        exo.playWhenReady = startPlaying

        playButton.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) {
                p.pause()
            } else {
                // 終了状態からの再生は最初から
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                p.play()
            }
        }
        prevButton.setOnClickListener { move(-1) }
        nextButton.setOnClickListener { move(1) }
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

    // 現在のファイルを1本だけ再生する（プレイリストにしないので自動で次へ進まない）
    private fun playCurrent(position: Long = 0L) {
        val exo = player ?: return
        val file = files.getOrNull(index) ?: return
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), position)
        exo.prepare()
        updateTitle()
    }

    private fun move(delta: Int) {
        val next = index + delta
        if (next in files.indices) {
            index = next
            playCurrent()
            player?.play()
        }
    }

    private fun currentFile(): File? = files.getOrNull(index)

    private fun updateTitle() {
        if (index in files.indices) titleView.text = "${files[index].name}\n(${index + 1}/${files.size})"
        // 端では押しても進めないので、ボタンを無効にして分かるようにする
        if (::prevButton.isInitialized) prevButton.isEnabled = index > 0
        if (::nextButton.isInitialized) nextButton.isEnabled = index < files.size - 1
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ViewerUtil.applyImmersive(this)
    }

    private fun format(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let {
            outState.putInt("index", index)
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

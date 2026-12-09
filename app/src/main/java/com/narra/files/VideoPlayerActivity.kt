package com.narra.files

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

class VideoPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var titleView: TextView
    private var files: List<File> = emptyList()
    private var wasPlaying = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(start) { Util.isVideo(it) }
        val startIndex = savedInstanceState?.getInt("index")
            ?: files.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)
        val startPosition = savedInstanceState?.getLong("position") ?: 0L
        val startPlaying = savedInstanceState?.getBoolean("playing") ?: true

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val playerView = PlayerView(this).apply {
            useController = true
            setShowNextButton(files.size > 1)
            setShowPreviousButton(files.size > 1)
        }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        root.addView(titleView, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.TOP })
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            titleView.setPadding(dp(10), bars.top + dp(6), dp(10), dp(6))
            insets
        }
        setContentView(root)

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        playerView.player = exo
        exo.setMediaItems(
            files.map { MediaItem.fromUri(Uri.fromFile(it)) },
            startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0)),
            startPosition
        )
        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                updateTitle()
            }
            override fun onPlayerError(error: PlaybackException) {
                val i = exo.currentMediaItemIndex
                val name = files.getOrNull(i)?.name ?: ""
                Toast.makeText(this@VideoPlayerActivity, "再生できませんでした: $name", Toast.LENGTH_LONG).show()
            }
        })
        exo.prepare()
        exo.playWhenReady = startPlaying
        updateTitle()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let {
            outState.putInt("index", it.currentMediaItemIndex)
            outState.putLong("position", it.currentPosition)
            outState.putBoolean("playing", it.playWhenReady)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun updateTitle() {
        val i = player?.currentMediaItemIndex ?: 0
        if (i in files.indices) titleView.text = "${files[i].name}  (${i + 1}/${files.size})"
    }

    override fun onStart() {
        super.onStart()
        if (wasPlaying) player?.play()
    }

    override fun onStop() {
        wasPlaying = player?.playWhenReady == true
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}

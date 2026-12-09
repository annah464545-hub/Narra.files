package com.narra.files

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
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
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private var files: List<File> = emptyList()
    private var index = 0
    private var wasPlaying = false
    private var errorHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(this, start) { Util.isVideo(it) }
        val startIndex = savedInstanceState?.getInt("index")
            ?: files.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)
        val startPosition = savedInstanceState?.getLong("position") ?: 0L
        val startPlaying = savedInstanceState?.getBoolean("playing") ?: true

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val playerView = PlayerView(this).apply {
            useController = true
            // 前後移動は自前のボタンで行い、勝手に次へ進まないようにする
            setShowNextButton(false)
            setShowPreviousButton(false)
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
        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        prevButton = Button(this).apply {
            text = "◀ 前へ"
            setOnClickListener { move(-1) }
        }
        nextButton = Button(this).apply {
            text = "次へ ▶"
            setOnClickListener { move(1) }
        }
        if (files.size > 1) {
            titleBar.addView(prevButton)
            titleBar.addView(nextButton)
        }
        root.addView(titleBar, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.TOP })
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            // カメラの穴（カットアウト）にタイトルやボタンが重ならないよう余白を入れる
            titleBar.setPadding(maxOf(bars.left, cut.left), 0, maxOf(bars.right, cut.right), 0)
            titleView.setPadding(dp(10), maxOf(bars.top, cut.top) + dp(6), dp(10), dp(6))
            // シークバーがジェスチャー領域に張り付かないよう下側に余白を入れる
            playerView.setPadding(0, 0, 0, maxOf(bars.bottom, cut.bottom))
            insets
        }
        // タイトルバーはコントローラと一緒に表示・非表示する
        playerView.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility -> titleBar.visibility = visibility })
        setContentView(root)
        ViewerUtil.applyImmersive(this)

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        playerView.player = exo
        index = startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0))
        playCurrent(startPosition)
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                // 終了時は勝手に次へ進まない（設定で自動送りを有効にした場合のみ進む）
                if (playbackState == Player.STATE_ENDED && Prefs(this@VideoPlayerActivity).autoAdvance) {
                    move(1)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (errorHandled) return
                errorHandled = true
                val file = files.getOrNull(index)
                val name = file?.name ?: ""
                Toast.makeText(this@VideoPlayerActivity, "再生できませんでした: $name", Toast.LENGTH_LONG).show()
                // 黒画面のままにせず、他のアプリで開く選択肢を出す
                if (file != null) ViewerUtil.openWithOther(this@VideoPlayerActivity, file)
                finish()
            }
        })
        exo.playWhenReady = startPlaying
    }

    // 現在のファイルを1本だけ再生する（プレイリストにしないので自動で次へ進まない）
    private fun playCurrent(position: Long = 0L) {
        val exo = player ?: return
        val file = files.getOrNull(index) ?: return
        errorHandled = false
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ViewerUtil.applyImmersive(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let {
            outState.putInt("index", index)
            outState.putLong("position", it.currentPosition)
            outState.putBoolean("playing", it.playWhenReady)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun updateTitle() {
        if (index in files.indices) titleView.text = "${files[index].name}  (${index + 1}/${files.size})"
        // 端では押しても進めないので、ボタンを無効にして分かるようにする
        if (::prevButton.isInitialized) prevButton.isEnabled = index > 0
        if (::nextButton.isInitialized) nextButton.isEnabled = index < files.size - 1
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

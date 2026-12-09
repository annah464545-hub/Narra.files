package com.narra.files

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object ViewerUtil {

    // カテゴリ・検索の一覧から開いたとき、その一覧の順序で前後移動するための一覧（MainActivityが設定）
    var overrideSiblings: List<File>? = null

    // ビューアー表示中は通知・時計・ナビゲーションを隠す（スワイプで一時表示）
    fun applyImmersive(activity: Activity) {
        val window = activity.window
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    }


    // 同じフォルダ内の同種ファイルを、一覧画面の現在の並び順で返す
    fun siblingsOf(context: Context, file: File, predicate: (File) -> Boolean): List<File> {
        val override = overrideSiblings?.filter { it.isFile && predicate(it) }
        if (!override.isNullOrEmpty() && override.any { it.absolutePath == file.absolutePath }) return override
        val parent = file.parentFile ?: return listOf(file)
        // MainActivity.sorted() と同じ比較（対象はファイルのみなのでフォルダ優先は不要）
        val comparator = when (Prefs(context).sortMode) {
            1 -> compareByDescending<File> { it.lastModified() }
            2 -> compareByDescending<File> { it.length() }
            3 -> compareBy<File> { Util.extOf(it) }.thenBy { it.name.lowercase() }
            else -> compareBy<File> { it.name.lowercase() }
        }
        val list = parent.listFiles()?.filter { it.isFile && predicate(it) }?.sortedWith(comparator)
        return if (list.isNullOrEmpty()) listOf(file) else list
    }

    fun uriFor(activity: Activity, file: File): Uri =
        FileProvider.getUriForFile(activity, "com.narra.files.provider", file)

    fun share(activity: Activity, file: File) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = Util.mimeOf(file)
                putExtra(Intent.EXTRA_STREAM, uriFor(activity, file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "共有"))
        } catch (e: Exception) {
            Toast.makeText(activity, "共有できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    fun openWithOther(activity: Activity, file: File) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uriFor(activity, file), Util.mimeOf(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "開くアプリを選択"))
        } catch (e: Exception) {
            Toast.makeText(activity, "開けるアプリが見つかりませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    // ゴミ箱へ移動する。成功したら true
    fun moveToTrash(activity: Activity, file: File): Boolean {
        val ok = Trash.moveToTrash(activity, file) { }
        Toast.makeText(activity, if (ok) "ゴミ箱へ移動しました" else "移動できませんでした", Toast.LENGTH_SHORT).show()
        return ok
    }
}

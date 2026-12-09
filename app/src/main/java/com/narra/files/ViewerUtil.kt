package com.narra.files

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object ViewerUtil {

    // 同じフォルダ内の同種ファイルを名前順に返す
    fun siblingsOf(file: File, predicate: (File) -> Boolean): List<File> {
        val parent = file.parentFile ?: return listOf(file)
        val list = parent.listFiles()?.filter { it.isFile && predicate(it) }?.sortedBy { it.name.lowercase() }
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

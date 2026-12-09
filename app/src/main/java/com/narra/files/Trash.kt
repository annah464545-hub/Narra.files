package com.narra.files

import android.content.Context
import java.io.File

data class TrashEntry(
    val trashPath: String,
    val originalPath: String,
    val deletedAt: Long,
    val size: Long
) {
    val name: String
        get() = if (originalPath.isNotEmpty()) File(originalPath).name
        else File(trashPath).name.substringAfter("_", File(trashPath).name)
}

object Trash {
    private fun indexFile(context: Context): File = File(context.filesDir, "trash_index.txt")

    fun trashDirFor(path: String): File = File(Util.volumeRootOf(path), ".NarraTrash")

    @Synchronized
    fun entries(context: Context): List<TrashEntry> {
        val f = indexFile(context)
        if (!f.exists()) return emptyList()
        val out = mutableListOf<TrashEntry>()
        f.readLines().forEach { line ->
            val p = line.split("\t")
            if (p.size >= 4) {
                val tp = p[0]
                if (File(tp).exists()) {
                    out.add(TrashEntry(tp, p[1], p[2].toLongOrNull() ?: 0L, p[3].toLongOrNull() ?: 0L))
                }
            }
        }
        // 索引に無いゴミ箱ファイル（索引が失われた場合など）も拾って復元できるようにする
        val known = out.map { it.trashPath }.toSet()
        trashDirs().forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (f.absolutePath !in known) {
                    out.add(TrashEntry(f.absolutePath, "", f.lastModified(), FileOps.sizeOf(f)))
                }
            }
        }
        return out.sortedByDescending { it.deletedAt }
    }

    private fun trashDirs(): List<File> {
        val dirs = mutableListOf(File("/storage/emulated/0/.NarraTrash"))
        File("/storage").listFiles()?.forEach { v ->
            if (v.isDirectory && v.name != "emulated" && v.name != "self") {
                dirs.add(File(v, ".NarraTrash"))
            }
        }
        return dirs.filter { it.isDirectory }
    }

    @Synchronized
    private fun save(context: Context, list: List<TrashEntry>) {
        val f = indexFile(context)
        val sb = StringBuilder()
        list.forEach { e ->
            sb.append(e.trashPath).append("\t").append(e.originalPath).append("\t")
                .append(e.deletedAt).append("\t").append(e.size).append("\n")
        }
        f.writeText(sb.toString())
    }

    /** ファイル/フォルダをゴミ箱へ移動する。成功したら true */
    fun moveToTrash(context: Context, file: File, progress: (String) -> Unit): Boolean {
        val dir = trashDirFor(file.absolutePath)
        if (!dir.exists()) dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val dest = Util.uniqueName(dir, stamp.toString() + "_" + file.name)
        val size = FileOps.sizeOf(file)
        val ok = FileOps.moveRaw(file, dest, progress)
        if (ok) {
            val list = entries(context).toMutableList()
            list.add(TrashEntry(dest.absolutePath, file.absolutePath, stamp, size))
            save(context, list)
        }
        return ok
    }

    // 復元結果: 0=失敗 1=元の場所へ復元 2=Downloadフォルダへ復元（元の場所が使えなかった場合）
    fun restore(context: Context, entry: TrashEntry, progress: (String) -> Unit): Int {
        val src = File(entry.trashPath)
        if (!src.exists()) return 0
        var result = 1
        var dest: File? = null
        if (entry.originalPath.isNotEmpty()) {
            val d = File(entry.originalPath)
            d.parentFile?.mkdirs()
            dest = if (d.exists()) Util.uniqueName(d.parentFile ?: d, d.name) else d
        }
        var ok = dest != null && FileOps.moveRaw(src, dest, progress)
        if (!ok) {
            // 元の場所へ戻せない場合はDownloadフォルダへ復元する
            val dl = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS
            )
            dl.mkdirs()
            val fallback = Util.uniqueName(dl, entry.name)
            ok = FileOps.moveRaw(src, fallback, progress)
            if (ok) result = 2
        }
        if (ok) {
            val list = entries(context).toMutableList()
            list.removeAll { it.trashPath == entry.trashPath }
            save(context, list.filter { it.originalPath.isNotEmpty() })
            return result
        }
        return 0
    }

    fun deletePermanently(context: Context, entry: TrashEntry): Boolean {
        val f = File(entry.trashPath)
        val ok = FileOps.deleteRaw(f)
        if (ok || !f.exists()) {
            val list = entries(context).toMutableList()
            list.removeAll { it.trashPath == entry.trashPath }
            save(context, list)
            return true
        }
        return false
    }

    fun emptyTrash(context: Context): Int {
        var count = 0
        entries(context).forEach { if (deletePermanently(context, it)) count++ }
        return count
    }
}

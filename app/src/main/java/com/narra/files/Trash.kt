package com.narra.files

import android.content.Context
import java.io.File

data class TrashEntry(
    val trashPath: String,
    val originalPath: String,
    val deletedAt: Long,
    val size: Long
) {
    val name: String get() = File(originalPath).name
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
        return out.sortedByDescending { it.deletedAt }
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

    fun restore(context: Context, entry: TrashEntry, progress: (String) -> Unit): Boolean {
        val src = File(entry.trashPath)
        if (!src.exists()) return false
        var dest = File(entry.originalPath)
        dest.parentFile?.mkdirs()
        if (dest.exists()) dest = Util.uniqueName(dest.parentFile ?: dest, dest.name)
        val ok = FileOps.moveRaw(src, dest, progress)
        if (ok) {
            val list = entries(context).toMutableList()
            list.removeAll { it.trashPath == entry.trashPath }
            save(context, list)
        }
        return ok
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

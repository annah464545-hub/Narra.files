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

    // 索引ファイルだけを読む（ゴミ箱フォルダの走査はしない）。索引が無い場合は空。
    private fun loadIndex(context: Context): MutableList<TrashEntry> {
        val out = mutableListOf<TrashEntry>()
        val f = indexFile(context)
        if (!f.exists()) return out
        try {
            f.readLines().forEach { line ->
                val p = line.split("\t")
                if (p.size >= 4) {
                    val tp = p[0]
                    if (File(tp).exists()) {
                        out.add(TrashEntry(tp, p[1], p[2].toLongOrNull() ?: 0L, p[3].toLongOrNull() ?: 0L))
                    }
                }
            }
        } catch (e: Exception) {
            // 索引が読めなくても、ゴミ箱フォルダの走査で拾えるようにする
        }
        return out
    }

    @Synchronized
    fun entries(context: Context): List<TrashEntry> {
        val out = loadIndex(context)
        // 索引に無いゴミ箱ファイル（索引ファイル自体が失われた場合など）も拾って復元できるようにする
        val known = out.map { it.trashPath }.toSet()
        trashDirs().forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (f.absolutePath !in known) {
                    // フォルダのサイズ計算は重いので走査時は行わない（-1 = 不明）
                    val sz = if (f.isFile) f.length() else -1L
                    // ゴミ箱へ入れた時刻はファイル名の先頭（<時刻>_<名前>）から読む。
                    // lastModifiedは元のファイルの更新時刻のまま残ることがあり、
                    // それで自動削除を判定すると、入れたばかりの古いファイルまで消えてしまう。
                    val stamp = f.name.substringBefore("_").toLongOrNull()
                    val now = System.currentTimeMillis()
                    val deletedAt = if (stamp != null && stamp in 1_000_000_000_000L..(now + 86_400_000L)) stamp else f.lastModified()
                    out.add(TrashEntry(f.absolutePath, "", deletedAt, sz))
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

    // 索引を保存する。途中で止まっても索引が壊れないよう、一時ファイルへ書いてから置き換える。
    // 元の場所の記録がある項目だけを索引に残す（記録の無い項目は走査で毎回拾う）。
    @Synchronized
    private fun save(context: Context, list: List<TrashEntry>) {
        val f = indexFile(context)
        val sb = StringBuilder()
        list.filter { it.originalPath.isNotEmpty() }.forEach { e ->
            sb.append(e.trashPath).append("\t").append(e.originalPath).append("\t")
                .append(e.deletedAt).append("\t").append(e.size).append("\n")
        }
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(sb.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(sb.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
            try { f.writeText(sb.toString()) } catch (e2: Exception) { }
        }
    }

    /** ファイル/フォルダをゴミ箱へ移動する。成功したら true */
    fun moveToTrash(context: Context, file: File, progress: (String) -> Unit): Boolean {
        val dir = trashDirFor(file.absolutePath)
        if (!dir.exists()) dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val dest = Util.uniqueName(dir, stamp.toString() + "_" + file.name)
        val size = FileOps.sizeOf(file)
        val originalPath = file.absolutePath
        val ok = FileOps.moveRaw(file, dest, progress)
        if (ok) {
            synchronized(this) {
                val list = loadIndex(context)
                list.add(TrashEntry(dest.absolutePath, originalPath, stamp, size))
                save(context, list)
            }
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
        if (!ok && src.exists()) {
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
            synchronized(this) {
                val list = loadIndex(context)
                list.removeAll { it.trashPath == entry.trashPath }
                save(context, list)
            }
            return result
        }
        return 0
    }

    fun deletePermanently(context: Context, entry: TrashEntry): Boolean {
        val f = File(entry.trashPath)
        val ok = FileOps.deleteRaw(f)
        if (ok || !f.exists()) {
            synchronized(this) {
                val list = loadIndex(context)
                list.removeAll { it.trashPath == entry.trashPath }
                save(context, list)
            }
            return true
        }
        return false
    }

    // 入れてから days 日たった項目を完全に削除する。削除した件数を返す。
    fun purgeOlderThan(context: Context, days: Int): Int {
        if (days <= 0) return 0
        val cutoff = System.currentTimeMillis() - days.toLong() * 24L * 60L * 60L * 1000L
        var count = 0
        entries(context).forEach { entry ->
            if (entry.deletedAt in 1..cutoff && deletePermanently(context, entry)) count++
        }
        return count
    }

    fun emptyTrash(context: Context): Int {
        var count = 0
        entries(context).forEach { if (deletePermanently(context, it)) count++ }
        return count
    }
}

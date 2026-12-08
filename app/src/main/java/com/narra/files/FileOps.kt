package com.narra.files

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ConflictAction { OVERWRITE, SKIP, RENAME }

object FileOps {

    fun sizeOf(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    fun countOf(file: File): Pair<Int, Int> {
        var files = 0
        var dirs = 0
        if (file.isDirectory) {
            file.walkTopDown().forEach {
                if (it == file) return@forEach
                if (it.isDirectory) dirs++ else files++
            }
        }
        return files to dirs
    }

    fun deleteRaw(file: File): Boolean {
        if (!file.exists()) return true
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRaw(it) }
        }
        return file.delete()
    }

    /** 同一ボリュームなら rename、だめならコピー＋削除 */
    fun moveRaw(src: File, dest: File, progress: (String) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        if (src.renameTo(dest)) return true
        val ok = copyRaw(src, dest, progress, AtomicBoolean(false))
        if (ok) deleteRaw(src)
        return ok
    }

    fun copyRaw(src: File, dest: File, progress: (String) -> Unit, cancel: AtomicBoolean): Boolean {
        if (cancel.get()) return false
        if (src.isDirectory) {
            dest.mkdirs()
            var allOk = true
            src.listFiles()?.forEach { child ->
                if (cancel.get()) return false
                if (!copyRaw(child, File(dest, child.name), progress, cancel)) allOk = false
            }
            return allOk
        }
        progress(src.name)
        return try {
            dest.parentFile?.mkdirs()
            BufferedInputStream(FileInputStream(src)).use { input ->
                BufferedOutputStream(FileOutputStream(dest)).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel.get()) return false
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            dest.setLastModified(src.lastModified())
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 複数ファイルを destDir へコピー/移動する。
     * conflict: 競合時に呼ばれる（UIスレッド側で解決して返す想定）。
     * 戻り値: 失敗した項目名のリスト
     */
    fun paste(
        sources: List<File>,
        destDir: File,
        move: Boolean,
        cancel: AtomicBoolean,
        progress: (String) -> Unit,
        conflict: (File) -> ConflictAction
    ): List<String> {
        val failures = mutableListOf<String>()
        var applyAll: ConflictAction? = null
        for (src in sources) {
            if (cancel.get()) break
            // 自分自身の中へのコピーは禁止
            if (src.isDirectory) {
                val srcPath = src.canonicalPath
                val dstPath = destDir.canonicalPath
                if (dstPath == srcPath || dstPath.startsWith(srcPath + File.separator)) {
                    failures.add(src.name + "（自分自身の中へはコピーできません）")
                    continue
                }
            }
            var dest = File(destDir, src.name)
            if (dest.exists()) {
                val action = applyAll ?: conflict(dest)
                if (action != ConflictAction.RENAME) applyAll = action
                when (action) {
                    ConflictAction.SKIP -> continue
                    ConflictAction.RENAME -> dest = Util.uniqueName(destDir, src.name)
                    ConflictAction.OVERWRITE -> {
                        if (src.canonicalPath == dest.canonicalPath) continue
                        deleteRaw(dest)
                    }
                }
            }
            val ok = if (move) {
                if (src.renameTo(dest)) true else {
                    val c = copyRaw(src, dest, progress, cancel)
                    if (c) deleteRaw(src)
                    c
                }
            } else {
                copyRaw(src, dest, progress, cancel)
            }
            if (!ok && !cancel.get()) failures.add(src.name)
        }
        return failures
    }

    fun zip(files: List<File>, zipFile: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            zipFile.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                for (f in files) {
                    if (cancel.get()) return false
                    addToZip(zos, f, f.name, cancel, progress)
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun addToZip(zos: ZipOutputStream, file: File, entryName: String, cancel: AtomicBoolean, progress: (String) -> Unit) {
        if (cancel.get()) return
        if (file.isDirectory) {
            val children = file.listFiles()
            if (children.isNullOrEmpty()) {
                zos.putNextEntry(ZipEntry("$entryName/"))
                zos.closeEntry()
            } else {
                children.forEach { addToZip(zos, it, "$entryName/" + it.name, cancel, progress) }
            }
            return
        }
        progress(file.name)
        zos.putNextEntry(ZipEntry(entryName))
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancel.get()) break
                val n = input.read(buf)
                if (n <= 0) break
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
    }

    fun unzip(zipFile: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            destDir.mkdirs()
            val destCanonical = destDir.canonicalPath
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    if (cancel.get()) return false
                    val outFile = File(destDir, entry.name)
                    // zip-slip 対策
                    if (!outFile.canonicalPath.startsWith(destCanonical + File.separator) && outFile.canonicalPath != destCanonical) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        progress(outFile.name)
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancel.get()) break
                                val n = zis.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                            }
                        }
                        if (entry.time > 0) outFile.setLastModified(entry.time)
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun search(root: File, query: String, showHidden: Boolean, cancel: AtomicBoolean, onFound: (File) -> Unit): Int {
        var count = 0
        val q = query.lowercase()
        fun walk(dir: File) {
            if (cancel.get() || count >= 1000) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (cancel.get() || count >= 1000) return
                if (!showHidden && child.name.startsWith(".")) continue
                if (child.name.lowercase().contains(q)) {
                    count++
                    onFound(child)
                }
                if (child.isDirectory) walk(child)
            }
        }
        walk(root)
        return count
    }
}

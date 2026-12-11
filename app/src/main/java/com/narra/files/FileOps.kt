package com.narra.files

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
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

    /** 同一ボリュームなら rename、だめならコピー＋削除。コピーが途中で失敗したら中途半端なコピーは残さない */
    fun moveRaw(src: File, dest: File, progress: (String) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        if (src.renameTo(dest)) return true
        val ok = copyRaw(src, dest, progress, AtomicBoolean(false))
        if (!ok) {
            deleteRaw(dest)
            return false
        }
        if (!deleteRaw(src)) {
            // 元を消せないまま両方残ると「復元したのにゴミ箱にも残る」状態になるため、コピー側を取り消す
            deleteRaw(dest)
            return false
        }
        return dest.exists()
    }

    fun copyRaw(src: File, dest: File, progress: (String) -> Unit, cancel: AtomicBoolean): Boolean {
        if (cancel.get()) return false
        if (src.isDirectory) {
            dest.mkdirs()
            if (!dest.isDirectory) return false
            val children = src.listFiles() ?: return false
            var allOk = true
            children.forEach { child ->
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
            if (dest.length() != src.length()) {
                dest.delete()
                return false
            }
            true
        } catch (e: Exception) {
            dest.delete()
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
                    if (c && !deleteRaw(src)) {
                        deleteRaw(dest)
                        false
                    } else c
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

    /** 形式に応じて解凍する（zip/jar, 7z, tar, tar.gz, tar.bz2, tar.xz, gz単体） */
    fun extract(archive: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        val name = archive.name.lowercase()
        return when {
            name.endsWith(".zip") || name.endsWith(".jar") -> unzip(archive, destDir, cancel, progress)
            name.endsWith(".7z") -> extract7z(archive, destDir, cancel, progress)
            name.endsWith(".tar") -> extractTar(archive, destDir, cancel, progress, null)
            name.endsWith(".tar.gz") || name.endsWith(".tgz") -> extractTar(archive, destDir, cancel, progress, "gz")
            name.endsWith(".tar.bz2") -> extractTar(archive, destDir, cancel, progress, "bz2")
            name.endsWith(".tar.xz") -> extractTar(archive, destDir, cancel, progress, "xz")
            name.endsWith(".gz") -> extractSingleGz(archive, destDir, cancel, progress)
            name.endsWith(".rar") -> extractRar(archive, destDir, cancel, progress)
            else -> false
        }
    }

    private fun extractRar(archive: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            destDir.mkdirs()
            Archive(archive).use { rar ->
                var header = rar.nextFileHeader()
                while (header != null) {
                    if (cancel.get()) return false
                    val entryName = header.fileName
                    val outFile = safeOutFile(destDir, entryName)
                    if (outFile != null) {
                        if (header.isDirectory) {
                            outFile.mkdirs()
                        } else if (header.isEncrypted) {
                            return false
                        } else {
                            progress(outFile.name)
                            outFile.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                                rar.extractFile(header, output)
                            }
                            val expected = header.fullUnpackSize
                            if (expected > 0 && outFile.length() != expected) return false
                        }
                    }
                    header = rar.nextFileHeader()
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun zip7z(files: List<File>, outFile: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            outFile.parentFile?.mkdirs()
            SevenZOutputFile(outFile).use { sevenZ ->
                for (f in files) {
                    if (cancel.get()) return false
                    addTo7z(sevenZ, f, f.name, cancel, progress)
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun addTo7z(sevenZ: SevenZOutputFile, file: File, entryName: String, cancel: AtomicBoolean, progress: (String) -> Unit) {
        if (cancel.get()) return
        if (file.isDirectory) {
            val children = file.listFiles()
            if (children.isNullOrEmpty()) {
                val entry = sevenZ.createArchiveEntry(file, entryName)
                sevenZ.putArchiveEntry(entry)
                sevenZ.closeArchiveEntry()
            } else {
                children.forEach { addTo7z(sevenZ, it, entryName + "/" + it.name, cancel, progress) }
            }
            return
        }
        progress(file.name)
        val entry = sevenZ.createArchiveEntry(file, entryName)
        sevenZ.putArchiveEntry(entry)
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancel.get()) break
                val n = input.read(buf)
                if (n <= 0) break
                sevenZ.write(buf, 0, n)
            }
        }
        sevenZ.closeArchiveEntry()
    }

    private fun safeOutFile(destDir: File, entryName: String): File? {
        val destCanonical = destDir.canonicalPath
        val normalized = entryName.replace('\\', '/')
        val outFile = File(destDir, normalized)
        val c = outFile.canonicalPath
        return if (c == destCanonical || c.startsWith(destCanonical + File.separator)) outFile else null
    }

    private fun extract7z(archive: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            destDir.mkdirs()
            SevenZFile.builder().setFile(archive).get().use { sevenZ ->
                var entry = sevenZ.nextEntry
                while (entry != null) {
                    if (cancel.get()) return false
                    val outFile = safeOutFile(destDir, entry.name)
                    if (outFile != null) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            progress(outFile.name)
                            outFile.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (cancel.get()) break
                                    val n = sevenZ.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    entry = sevenZ.nextEntry
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun extractTar(archive: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit, comp: String?): Boolean {
        return try {
            destDir.mkdirs()
            val raw = BufferedInputStream(FileInputStream(archive))
            val input = when (comp) {
                "gz" -> GzipCompressorInputStream(raw)
                "bz2" -> BZip2CompressorInputStream(raw)
                "xz" -> XZCompressorInputStream(raw)
                else -> raw
            }
            TarArchiveInputStream(input).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (cancel.get()) return false
                    val outFile = safeOutFile(destDir, entry.name)
                    if (outFile != null) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            progress(outFile.name)
                            outFile.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (cancel.get()) break
                                    val n = tar.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    entry = tar.nextEntry
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun extractSingleGz(archive: File, destDir: File, cancel: AtomicBoolean, progress: (String) -> Unit): Boolean {
        return try {
            destDir.mkdirs()
            val outName = archive.name.removeSuffix(".gz").removeSuffix(".GZ")
            val outFile = File(destDir, outName)
            progress(outFile.name)
            GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive))).use { input ->
                BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel.get()) return false
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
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
                if (child.name.startsWith(".trashed-")) continue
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

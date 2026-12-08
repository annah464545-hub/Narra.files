package com.narra.files

import android.webkit.MimeTypeMap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Util {
    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "-"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = -1
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format(Locale.US, "%.1f %s", v, units[i])
    }

    fun formatDate(millis: Long): String {
        if (millis <= 0) return "-"
        return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN).format(Date(millis))
    }

    fun extOf(file: File): String = file.extension.lowercase(Locale.ROOT)

    fun mimeOf(file: File): String {
        val ext = extOf(file)
        if (ext.isEmpty()) return "*/*"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    fun isImage(file: File): Boolean = extOf(file) in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    fun isVideo(file: File): Boolean = extOf(file) in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "ts", "m4v")
    fun isAudio(file: File): Boolean = extOf(file) in setOf("mp3", "wav", "ogg", "flac", "m4a", "aac", "opus")
    fun isArchive(file: File): Boolean = extOf(file) in setOf("zip", "jar", "7z", "tar", "gz", "tgz", "bz2", "xz", "rar")
    fun isExtractable(file: File): Boolean = isArchive(file)
    fun isText(file: File): Boolean = extOf(file) in setOf(
        "txt", "md", "json", "xml", "html", "htm", "csv", "log", "ini", "cfg", "yaml", "yml",
        "kt", "java", "js", "css", "py", "sh", "properties", "toml", "gradle", "srt"
    )

    fun typeLabel(file: File): String {
        if (file.isDirectory) return "フォルダ"
        return when {
            isImage(file) -> "画像"
            isVideo(file) -> "動画"
            isAudio(file) -> "音声"
            extOf(file) == "apk" -> "Androidアプリ (APK)"
            isArchive(file) -> "アーカイブ"
            extOf(file) == "pdf" -> "PDF"
            isText(file) -> "テキスト"
            else -> "ファイル"
        }
    }

    /** 種類ごとのタイル色（ARGB） */
    fun tileColor(file: File): Int {
        if (file.isDirectory) return 0xFF2E7D5B.toInt()
        return when {
            isImage(file) -> 0xFF7A4FA3.toInt()
            isVideo(file) -> 0xFFB0413E.toInt()
            isAudio(file) -> 0xFF3E6FB0.toInt()
            extOf(file) == "apk" -> 0xFF4C8C2B.toInt()
            isArchive(file) -> 0xFFB07D2B.toInt()
            extOf(file) == "pdf" -> 0xFF9E3B3B.toInt()
            isText(file) -> 0xFF5A6B7A.toInt()
            else -> 0xFF6B6B6B.toInt()
        }
    }

    fun tileText(file: File): String {
        if (file.isDirectory) return ""
        val e = extOf(file)
        return if (e.isEmpty()) "?" else e.take(4).uppercase(Locale.ROOT)
    }

    fun volumeRootOf(path: String): String {
        val parts = path.split("/").filter { it.isNotEmpty() }
        if (parts.size >= 3 && parts[0] == "storage" && parts[1] == "emulated") return "/storage/emulated/0"
        if (parts.size >= 2 && parts[0] == "storage") return "/storage/" + parts[1]
        return "/storage/emulated/0"
    }

    fun uniqueName(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }
}

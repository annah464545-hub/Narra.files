package com.narra.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// ファイルの由来（どのSNS/メッセージアプリから保存されたか）を判定し、小さなバッジ画像を作る。
object OriginBadge {

    // 由来として表示するSNS・メッセージアプリ（パッケージ名 → 表示名・ブランド色・代替文字）
    private val SNS: Map<String, Triple<String, Int, String>> = mapOf(
        "com.whatsapp" to Triple("WhatsApp", 0xFF25D366.toInt(), "W"),
        "com.whatsapp.w4b" to Triple("WhatsApp", 0xFF25D366.toInt(), "W"),
        "org.telegram.messenger" to Triple("Telegram", 0xFF229ED9.toInt(), "T"),
        "org.telegram.messenger.web" to Triple("Telegram", 0xFF229ED9.toInt(), "T"),
        "jp.naver.line.android" to Triple("LINE", 0xFF06C755.toInt(), "L"),
        "com.instagram.android" to Triple("Instagram", 0xFFE1306C.toInt(), "I"),
        "com.facebook.katana" to Triple("Facebook", 0xFF1877F2.toInt(), "f"),
        "com.facebook.orca" to Triple("Messenger", 0xFF0084FF.toInt(), "M"),
        "com.twitter.android" to Triple("X", 0xFF000000.toInt(), "X"),
        "com.zhiliaoapp.musically" to Triple("TikTok", 0xFF000000.toInt(), "♪"),
        "com.ss.android.ugc.trill" to Triple("TikTok", 0xFF000000.toInt(), "♪"),
        "com.ss.android.ugc.aweme" to Triple("TikTok", 0xFF000000.toInt(), "♪"),
        "com.snapchat.android" to Triple("Snapchat", 0xFFFFFC00.toInt(), "S"),
        "com.discord" to Triple("Discord", 0xFF5865F2.toInt(), "D"),
        "com.pinterest" to Triple("Pinterest", 0xFFE60023.toInt(), "P"),
        "com.reddit.frontpage" to Triple("Reddit", 0xFFFF4500.toInt(), "R"),
        "com.linkedin.android" to Triple("LinkedIn", 0xFF0A66C2.toInt(), "in"),
        "com.tencent.mm" to Triple("WeChat", 0xFF07C160.toInt(), "微"),
        "com.kakao.talk" to Triple("KakaoTalk", 0xFFFEE500.toInt(), "K"),
        "org.thoughtcrime.securesms" to Triple("Signal", 0xFF3A76F0.toInt(), "S"),
        "com.viber.voip" to Triple("Viber", 0xFF7360F2.toInt(), "V"),
        "com.skype.raider" to Triple("Skype", 0xFF00AFF0.toInt(), "S"),
        "com.slack" to Triple("Slack", 0xFF611F69.toInt(), "#"),
        "com.microsoft.teams" to Triple("Teams", 0xFF6264A7.toInt(), "T"),
        "com.xingin.xhs" to Triple("RED", 0xFFFF2442.toInt(), "R")
    )

    // フォルダ名から由来を推定する（Pictures/Instagram など）
    private val FOLDER_HINTS: Map<String, String> = mapOf(
        "instagram" to "com.instagram.android",
        "facebook" to "com.facebook.katana",
        "twitter" to "com.twitter.android",
        "line" to "jp.naver.line.android",
        "tiktok" to "com.zhiliaoapp.musically",
        "telegram" to "org.telegram.messenger",
        "whatsapp" to "com.whatsapp",
        "messenger" to "com.facebook.orca",
        "discord" to "com.discord",
        "snapchat" to "com.snapchat.android",
        "pinterest" to "com.pinterest",
        "signal" to "org.thoughtcrime.securesms",
        "wechat" to "com.tencent.mm",
        "kakaotalk" to "com.kakao.talk",
        "viber" to "com.viber.voip",
        "reddit" to "com.reddit.frontpage",
        "skype" to "com.skype.raider",
        "slack" to "com.slack",
        "teams" to "com.microsoft.teams",
        "linkedin" to "com.linkedin.android"
    )

    fun snsPackages(): List<String> = SNS.keys.toList()

    fun snsName(pkg: String): String = SNS[pkg]?.first ?: pkg

    fun isSns(pkg: String): Boolean = SNS.containsKey(pkg)

    // 同じSNSの別パッケージ（WhatsApp Business、Telegram Web、TikTokの地域版など）を
    // 一覧で二重に出さないよう、代表パッケージに寄せる
    private val CANONICAL: Map<String, String> = mapOf(
        "com.whatsapp.w4b" to "com.whatsapp",
        "org.telegram.messenger.web" to "org.telegram.messenger",
        "com.ss.android.ugc.trill" to "com.zhiliaoapp.musically",
        "com.ss.android.ugc.aweme" to "com.zhiliaoapp.musically"
    )

    private fun canonical(pkg: String): String = CANONICAL[pkg] ?: pkg

    // 旧版で保存されたタブ（@sns:com.whatsapp.w4b等）も代表に寄せて開けるようにする
    fun canonicalSns(pkg: String): String = canonical(pkg)

    // SNSアプリ内部のデータ（暗号化バックアップやデータベース等）は一覧に出さない
    private fun isInternalSnsFile(file: File): Boolean {
        val name = file.name
        val lower = name.lowercase()
        if (name.startsWith(".")) return true
        // MediaStore経由ではフォルダ走査の除外（Databases/Backups等）が効かないため、
        // パスの途中にある内部フォルダ名でも判定する
        val segments = file.absolutePath.lowercase().split("/")
        if (segments.any {
                it == "databases" || it == "backups" || it == "backup" || it == ".thumbnails"
            }) return true
        if (lower.startsWith(".trashed-")) return true
        val ext = lower.substringAfterLast('.', "")
        if (ext.startsWith("crypt")) return true
        if (ext == "db" || ext == "bak" || ext == "db-journal" || ext == "wal" || ext == "shm" ||
            ext == "tmp" || ext == "cache" || ext == "thumb" || ext == "part") return true
        if (lower.contains(".db.") || lower.endsWith(".db") || lower.endsWith("-journal")) return true
        if (lower.startsWith("msgstore") || lower.startsWith("chatsettings") ||
            lower.startsWith("stickers_db") || lower.startsWith("offloaded-") ||
            lower.startsWith("axolotl") || lower.startsWith("wa.db") ||
            lower.startsWith("backup_settings") || lower.startsWith("wa_backup")) return true
        return false
    }

    // SNSごとのファイルを集める（MediaStoreの所有者情報＋SNSフォルダの走査）
    fun collectSnsFiles(context: Context): Map<String, List<File>> {
        val byPkg = mutableMapOf<String, MutableMap<String, File>>()
        fun add(pkg: String, file: File) {
            if (!file.isFile || isInternalSnsFile(file)) return
            byPkg.getOrPut(canonical(pkg)) { mutableMapOf() }[file.absolutePath] = file
        }
        // 1) MediaStoreの所有者情報（Download等に保存されたメディアも拾える）
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val uri = MediaStore.Files.getContentUri("external")
                val projection = arrayOf(
                    MediaStore.MediaColumns.DATA,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME
                )
                context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                    val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    val ownerIdx = c.getColumnIndex(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
                    if (dataIdx < 0 || ownerIdx < 0) return@use
                    while (c.moveToNext()) {
                        val owner = c.getString(ownerIdx) ?: continue
                        if (!SNS.containsKey(owner)) continue
                        val path = c.getString(dataIdx) ?: continue
                        add(owner, File(path))
                    }
                }
            } catch (e: Exception) { }
        }
        // 2) SNS専用フォルダの走査（メディア以外のファイルも拾う）
        val roots = mutableListOf(File("/storage/emulated/0"))
        File("/storage").listFiles()?.forEach { v ->
            if (v.isDirectory && v.name != "emulated" && v.name != "self") roots.add(v)
        }
        fun walk(dir: File, pkgIn: String, depth: Int) {
            if (depth > 5) return
            val pkg = canonical(pkgIn)
            val list = byPkg.getOrPut(pkg) { mutableMapOf() }
            if (list.size >= 1000) return
            dir.listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    val dn = f.name.lowercase()
                    if (!f.name.startsWith(".") && dn != "databases" && dn != "backups") walk(f, pkg, depth + 1)
                } else {
                    add(pkg, f)
                }
            }
        }
        roots.forEach { root ->
            SNS.keys.forEach { pkg ->
                val mediaDir = File(root, "Android/media/$pkg")
                if (mediaDir.isDirectory) walk(mediaDir, pkg, 0)
            }
            // フォルダ名の大文字小文字はSNSごとに違う（WhatsApp / TikTok / WeChat 等）ため、
            // 名前を組み立てず、実際の子フォルダ名を小文字化して照合する
            val hintBases = listOf(root) + listOf("Pictures", "Movies", "DCIM", "Download").map { File(root, it) }
            hintBases.forEach { base ->
                base.listFiles()?.forEach { child ->
                    if (!child.isDirectory) return@forEach
                    val lower = child.name.lowercase()
                    val pkg = FOLDER_HINTS[lower] ?: FOLDER_HINTS.entries.firstOrNull { (hint, _) ->
                        lower.startsWith(hint + " ") || lower.startsWith(hint + "_") || lower.startsWith(hint + "-")
                    }?.value
                    if (pkg != null) walk(child, pkg, 0)
                }
            }
        }
        return byPkg.mapValues { (_, files) ->
            files.values.sortedByDescending { it.lastModified() }.take(1000)
        }.filterValues { it.isNotEmpty() }
    }

    private val pathCache = ConcurrentHashMap<String, String>()
    private val badgeCache = ConcurrentHashMap<String, Bitmap>()

    // パスの形から由来パッケージを推定する（速い判定。MediaStoreは使わない）
    // ファイルの場合は末尾（ファイル名自体）を判定に使わない。
    // 「line_xxx.jpg」のような名前だけでLINE由来と誤判定しないため。
    fun packageForPath(path: String, isDirectory: Boolean = true): String? {
        val all = path.split("/")
        val segments = if (isDirectory) all else all.dropLast(1)
        // Android/media/<パッケージ名>/… の形
        val mediaIdx = segments.indexOf("media")
        if (mediaIdx >= 0 && mediaIdx + 1 < segments.size) {
            val pkg = segments[mediaIdx + 1]
            if (SNS.containsKey(pkg)) return canonical(pkg)
        }
        for (seg in segments) {
            if (SNS.containsKey(seg)) return canonical(seg)
            val lower = seg.lowercase()
            FOLDER_HINTS[lower]?.let { return canonical(it) }
            // 「WhatsApp Images」のようにSNS名で始まるフォルダ名も拾う
            for ((hint, pkg) in FOLDER_HINTS) {
                if (lower.startsWith(hint + " ") || lower.startsWith(hint + "_") || lower.startsWith(hint + "-")) return canonical(pkg)
            }
        }
        return null
    }

    // MediaStoreの所有者情報から由来を引く（Android 11以降。Download等に保存されたメディア向け）
    private fun ownerPackage(context: Context, file: File): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            val uri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
            context.contentResolver.query(
                uri, projection,
                MediaStore.MediaColumns.DATA + "=?",
                arrayOf(file.absolutePath), null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    // 由来パッケージを解決する（パス推定 → MediaStoreの順）。SNSでなければ null。
    fun resolve(context: Context, file: File): String? {
        pathCache[file.absolutePath]?.let { return it.ifEmpty { null } }
        var pkg = packageForPath(file.absolutePath, isDirectory = false)
        if (pkg == null) {
            val owner = ownerPackage(context, file)
            if (owner != null && SNS.containsKey(owner)) pkg = canonical(owner)
        }
        pathCache[file.absolutePath] = pkg ?: ""
        return pkg
    }

    // バッジ画像（白い円の上にアプリのアイコン。アプリが無い場合はブランド色＋文字）
    fun badgeBitmap(context: Context, pkg: String): Bitmap? {
        badgeCache[pkg]?.let { return it }
        val info = SNS[pkg] ?: return null
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = 0xFFDDDDDD.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        canvas.drawCircle(size / 2f, size / 2f, size / 2f - 2f, paint)
        paint.style = Paint.Style.FILL

        // 代表パッケージが入っていない端末（地域版TikTok等）でも実アイコンが出るよう、
        // 同じSNSの別パッケージも順に試す
        val iconCandidates = listOf(pkg) + SNS.keys.filter { it != pkg && canonical(it) == pkg }
        val icon = iconCandidates.firstNotNullOfOrNull { candidate ->
            try {
                context.packageManager.getApplicationIcon(candidate)
            } catch (e: Exception) {
                null
            }
        }
        if (icon != null) {
            val inset = (size * 0.14f).toInt()
            icon.setBounds(inset, inset, size - inset, size - inset)
            icon.draw(canvas)
        } else {
            paint.color = info.second
            canvas.drawCircle(size / 2f, size / 2f, size * 0.36f, paint)
            // 黄色系（Snapchat・KakaoTalk等）は白文字だと読めないため、明るい色では濃い文字にする
            val r = Color.red(info.second); val g = Color.green(info.second); val b = Color.blue(info.second)
            val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            paint.color = if (luminance > 0.65) 0xFF222222.toInt() else Color.WHITE
            paint.textSize = size * 0.34f
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
            val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
            canvas.drawText(info.third, size / 2f, y, paint)
        }
        badgeCache[pkg] = bmp
        return bmp
    }
}

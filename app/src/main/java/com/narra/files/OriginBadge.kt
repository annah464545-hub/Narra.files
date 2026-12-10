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
        "reddit" to "com.reddit.frontpage"
    )

    private val pathCache = ConcurrentHashMap<String, String>()
    private val badgeCache = ConcurrentHashMap<String, Bitmap>()

    // パスの形から由来パッケージを推定する（速い判定。MediaStoreは使わない）
    fun packageForPath(path: String): String? {
        val segments = path.split("/")
        // Android/media/<パッケージ名>/… の形
        val mediaIdx = segments.indexOf("media")
        if (mediaIdx >= 0 && mediaIdx + 1 < segments.size) {
            val pkg = segments[mediaIdx + 1]
            if (SNS.containsKey(pkg)) return pkg
        }
        for (seg in segments) {
            if (SNS.containsKey(seg)) return seg
            FOLDER_HINTS[seg.lowercase()]?.let { return it }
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
        var pkg = packageForPath(file.absolutePath)
        if (pkg == null) {
            val owner = ownerPackage(context, file)
            if (owner != null && SNS.containsKey(owner)) pkg = owner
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

        val icon = try {
            context.packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
        if (icon != null) {
            val inset = (size * 0.14f).toInt()
            icon.setBounds(inset, inset, size - inset, size - inset)
            icon.draw(canvas)
        } else {
            paint.color = info.second
            canvas.drawCircle(size / 2f, size / 2f, size * 0.36f, paint)
            paint.color = Color.WHITE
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

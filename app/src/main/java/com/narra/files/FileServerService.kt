package com.narra.files

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.NetworkInterface

class FileServerService : Service() {

    companion object {
        const val PORT = 8765
        @Volatile var running: Boolean = false
        @Volatile var pin: String = ""
        @Volatile var url: String = ""
        @Volatile var shareDirPath: String = ""
    }

    private var server: NarraHttpServer? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        startServer()
        return START_STICKY
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun startServer() {
        if (running) return
        val shareDir = File(Environment.getExternalStorageDirectory(), "Download/NarraShare")
        shareDir.mkdirs()
        shareDirPath = shareDir.absolutePath
        pin = (1000..9999).random().toString()
        val ip = localIp() ?: "127.0.0.1"
        url = "http://$ip:$PORT/"
        try {
            server = NarraHttpServer(PORT, shareDir, pin).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            running = true
        } catch (e: Exception) {
            running = false
            stopSelf()
            return
        }
        registerNsd()
        startForeground(1001, buildNotification())
    }

    private fun stopServer() {
        try { server?.stop() } catch (e: Exception) { }
        server = null
        unregisterNsd()
        running = false
    }

    private fun localIp(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
                }
            }
        } catch (e: Exception) { }
        return null
    }

    private fun registerNsd() {
        try {
            nsdManager = getSystemService(NsdManager::class.java)
            val info = NsdServiceInfo().apply {
                serviceName = "Narra Files (${Build.MODEL})"
                serviceType = "_narra._tcp"
                port = PORT
            }
            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(si: NsdServiceInfo) { }
                override fun onRegistrationFailed(si: NsdServiceInfo, code: Int) { }
                override fun onServiceUnregistered(si: NsdServiceInfo) { }
                override fun onUnregistrationFailed(si: NsdServiceInfo, code: Int) { }
            }
            nsdManager?.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) { }
    }

    private fun unregisterNsd() {
        try {
            registrationListener?.let { nsdManager?.unregisterService(it) }
        } catch (e: Exception) { }
        registrationListener = null
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        val channelId = "narra_server"
        manager.createNotificationChannel(
            NotificationChannel(channelId, "ファイル送信・受信サーバー", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, FileServerService::class.java).setAction("STOP"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("Narra Files サーバー稼働中")
            .setContentText("$url  PIN: $pin")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "停止", stopIntent).build())
            .setOngoing(true)
            .build()
    }
}

class NarraHttpServer(port: Int, private val shareDir: File, private val pin: String) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val params = session.parameters
        val givenPin = params["pin"]?.firstOrNull() ?: ""
        if (givenPin != pin) {
            return newFixedLengthResponse(
                Response.Status.OK, "text/html; charset=utf-8", pinPage()
            )
        }
        return when {
            session.method == Method.POST && session.uri == "/upload" -> handleUpload(session)
            session.uri == "/download" -> handleDownload(params["name"]?.firstOrNull() ?: "")
            else -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", mainPage())
        }
    }

    private fun pinPage(): String = """
        <!DOCTYPE html><html lang="ja"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Narra Files</title></head><body style="font-family:sans-serif;max-width:480px;margin:40px auto;padding:0 16px">
        <h2>Narra Files ファイル送信・受信</h2>
        <p>端末に表示されている4桁のPINを入力してください。</p>
        <form method="get" action="/">
        <input name="pin" inputmode="numeric" maxlength="4" style="font-size:20px;padding:8px;width:120px" autofocus>
        <button type="submit" style="font-size:16px;padding:8px 16px">接続</button>
        </form></body></html>
    """.trimIndent()

    private fun mainPage(message: String = ""): String {
        val files = shareDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() } ?: emptyList()
        val rows = files.joinToString("\n") { f ->
            val enc = java.net.URLEncoder.encode(f.name, "UTF-8")
            """<li style="margin:6px 0"><a href="/download?name=$enc&pin=$pin">${escapeHtml(f.name)}</a> (${formatSize(f.length())})</li>"""
        }
        return """
        <!DOCTYPE html><html lang="ja"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Narra Files</title></head><body style="font-family:sans-serif;max-width:640px;margin:24px auto;padding:0 16px">
        <h2>Narra Files ファイル送信・受信</h2>
        ${if (message.isNotEmpty()) "<p style=\"background:#e3f2fd;padding:10px;border-radius:8px\">${escapeHtml(message)}</p>" else ""}
        <h3>この端末へファイルを送る</h3>
        <form method="post" action="/upload" enctype="multipart/form-data">
        <input type="hidden" name="pin" value="$pin">
        <input type="file" name="files" multiple style="font-size:16px">
        <button type="submit" style="font-size:16px;padding:8px 16px;margin-top:8px">送信</button>
        </form>
        <h3>この端末から受け取る（Download/NarraShare）</h3>
        <ul style="list-style:none;padding:0">$rows</ul>
        ${if (files.isEmpty()) "<p>共有フォルダにファイルがありません。Download/NarraShare に入れたファイルがここに出ます。</p>" else ""}
        </body></html>
        """.trimIndent()
    }

    private fun handleUpload(session: IHTTPSession): Response {
        val tempFiles = HashMap<String, String>()
        return try {
            session.parseBody(tempFiles)
            var saved = 0
            val names = session.parameters["files"] ?: emptyList()
            names.forEachIndexed { index, name ->
                val tempPath = tempFiles["files"] ?: tempFiles.values.elementAtOrNull(index)
                if (tempPath != null && name.isNotEmpty()) {
                    val dest = uniqueFile(shareDir, File(name).name)
                    File(tempPath).inputStream().use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                    saved++
                }
            }
            newFixedLengthResponse(
                Response.Status.OK, "text/html; charset=utf-8",
                mainPage("${saved} 件のファイルを受け取りました（Download/NarraShare に保存）")
            )
        } catch (e: Exception) {
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR, "text/html; charset=utf-8",
                mainPage("受け取りに失敗しました: ${e.message}")
            )
        }
    }

    private fun handleDownload(name: String): Response {
        val file = File(shareDir, File(name).name)
        if (!file.isFile) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "ファイルが見つかりません")
        }
        val mime = getMimeTypeForFile(file.name) ?: "application/octet-stream"
        val res = newChunkedResponse(Response.Status.OK, mime, FileInputStream(file))
        res.addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
        return res
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext")
            i++
        }
        return candidate
    }

    private fun formatSize(size: Long): String = when {
        size >= 1024 * 1024 * 1024 -> String.format("%.1f GB", size / 1073741824.0)
        size >= 1024 * 1024 -> String.format("%.1f MB", size / 1048576.0)
        size >= 1024 -> String.format("%.1f KB", size / 1024.0)
        else -> "$size B"
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

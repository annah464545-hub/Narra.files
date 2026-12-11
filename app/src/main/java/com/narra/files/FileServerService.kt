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
        // Narra同士の送信リクエスト（受信側が許可するまで待つ）
        @Volatile var pendingId: String = ""
        @Volatile var pendingSender: String = ""
        @Volatile var pendingFiles: List<String> = emptyList()
        @Volatile var pendingState: String = "none" // none / waiting / accepted / rejected
        @Volatile var pendingSince: Long = 0L // 現在の状態に入った時刻（期限切れ判定用）
        @Volatile var lastReceivedCount: Int = 0
        @Volatile var lastReceivedNames: List<String> = emptyList()
        @Volatile var lastReceivedAt: Long = 0L
        // アプリ表示中の自動起動かどうか（手動起動のときはアプリを閉じても止めない）
        @Volatile var autoStarted: Boolean = false
        // アプリ全体（ビューア等を含む）が前面にあるか。MainActivityのライフサイクル監視が更新する
        @Volatile var appForeground: Boolean = false
        // アップロード本文の受信中かどうか（受信中に自動停止しないため）
        @Volatile var uploading: Boolean = false
        // 手動で停止したら、アプリを開き直すまで自動待機を再開しない
        @Volatile var autoSuppressed: Boolean = false

        // 待機方式に応じて受信待機を開始する
        // 自動待機：手動停止中でなければAUTO起動。常時待機：手動起動として開始。手動起動：何もしない
        fun ensureAutoStarted(context: android.content.Context) {
            if (running) return
            val prefs = Prefs(context)
            when (prefs.receiveMode) {
                0 -> {
                    if (autoSuppressed || prefs.autoReceiveSuppressed) return
                    try {
                        val intent = Intent(context, FileServerService::class.java).putExtra("AUTO", true)
                        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
                    } catch (e: Exception) { }
                }
                1 -> {
                    try {
                        val intent = Intent(context, FileServerService::class.java)
                        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
                    } catch (e: Exception) { }
                }
                else -> { }
            }
        }

        // 自動起動分だけを止める。許可待ち・受信中・アップロード中は止めない
        // （止めると送信側がPINに切り替えてもサーバー自体が無くて届かないため）。
        // 止めなかった分は、受信が終わってアプリが背面のままなら watch が止める。
        fun stopAutoIfIdle(context: android.content.Context) {
            if (!running || !autoStarted) return
            if (uploading || pendingState == "accepted" || pendingState == "waiting") return
            try {
                context.stopService(Intent(context, FileServerService::class.java))
            } catch (e: Exception) { }
        }

        // サーバー側で状態が変わったときに、見張りをすぐ起こすための通知口
        // （定期確認の間隔を長くしても、通知の遅れが出ないようにするため）
        @Volatile var eventListener: (() -> Unit)? = null

        fun pokeWatcher() {
            try { eventListener?.invoke() } catch (e: Exception) { }
        }

        fun acceptPending() {
            if (pendingState == "waiting") {
                pendingState = "accepted"
                pendingSince = System.currentTimeMillis()
                pokeWatcher()
            }
        }
        fun rejectPending() {
            if (pendingState == "waiting") {
                pendingState = "rejected"
                pendingSince = System.currentTimeMillis()
                pokeWatcher()
            }
        }
        fun clearPending() {
            pendingId = ""
            pendingSender = ""
            pendingFiles = emptyList()
            pendingState = "none"
            pendingSince = 0L
        }

        // 送信側が諦めたリクエストが「waiting」のまま残らないように期限切れにする。
        // 送信側の待ちは90秒なので、受信側は120秒で切る。拒否済みは30秒で片付ける。
        // 「accepted」はアップロード中（本文の読み取り完了後に判定される）ため期限切れにしない。
        fun expireStalePending(now: Long = System.currentTimeMillis()) {
            if (pendingSince <= 0L) return
            val age = now - pendingSince
            if (pendingState == "waiting" && age > 120_000L) clearPending()
            else if (pendingState == "rejected" && age > 30_000L) clearPending()
        }
    }

    private var server: NarraHttpServer? = null
    private val watchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastWatchedState = "none"
    private var lastWatchedReceivedAt = 0L
    private val watchRunnable = object : Runnable {
        override fun run() {
            expireStalePending()
            // 自動待機のままアプリが背面にいて、受信も許可待ちも無ければ止める。
            // 許可済みアップロード中に背面へ回った場合も、受信完了後にここで止まる
            // （従来は誰も止めず、サーバーが稼働し続けていた）。
            // 設定で自動待機をオフにした場合も、受信が一段落したら前面でも止める
            // （オフにした瞬間に受信中だと止められず、その後も稼働し続けていたため）。
            val autoOff = Prefs(this@FileServerService).receiveMode != 0
            if (autoStarted && !uploading &&
                pendingState != "accepted" && pendingState != "waiting" &&
                (!appForeground || autoOff)
            ) {
                stopSelf()
                return
            }
            if (lastReceivedAt != lastWatchedReceivedAt) {
                lastWatchedReceivedAt = lastReceivedAt
                if (lastReceivedCount > 0) notifyReceived()
            }
            val state = pendingState
            if (state != lastWatchedState) {
                if (state == "waiting") notifyPendingRequest() else cancelPendingNotification()
                lastWatchedState = state
            }
            // 電池節約：何も起きていないときは確認間隔を長くする。
            // 状態変化は pokeWatcher で即座に起こされるため、通知が遅れることはない。
            val busy = uploading || pendingState == "waiting" || pendingState == "accepted"
            val delay = when {
                busy -> 1000L
                appForeground -> 5000L
                else -> 15000L
            }
            watchHandler.postDelayed(this, delay)
        }
    }

    private fun notifyPendingRequest() {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            val channelId = "narra_receive"
            manager.createNotificationChannel(
                NotificationChannel(channelId, "ファイル受信リクエスト", NotificationManager.IMPORTANCE_HIGH)
            )
            val openIntent = PendingIntent.getActivity(
                this, 2,
                Intent(this, MainActivity::class.java)
                    .putExtra("show_receive", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val filesText = pendingFiles.joinToString("、")
            val notification = Notification.Builder(this, channelId)
                .setContentTitle("ファイル送信リクエスト")
                .setContentText("$pendingSender から $filesText")
                .setStyle(Notification.BigTextStyle().bigText("$pendingSender から送信リクエストが届いています。タップして許可してください。\n$filesText"))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_CALL)
                .build()
            manager.notify(2002, notification)
        } catch (e: Exception) { }
    }

    private fun cancelPendingNotification() {
        try {
            getSystemService(NotificationManager::class.java).cancel(2002)
        } catch (e: Exception) { }
    }

    private fun notifyReceived() {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            val sound = Prefs(this).receiveSound
            val channelId = if (sound) "narra_done_sound" else "narra_done_silent"
            val channel = NotificationChannel(
                channelId, "送受信の完了",
                if (sound) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            )
            if (!sound) channel.setSound(null, null)
            manager.createNotificationChannel(channel)
            val openIntent = PendingIntent.getActivity(
                this, 3,
                Intent(this, MainActivity::class.java)
                    .putExtra("open_dir", shareDirPath)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val namesText = lastReceivedNames.joinToString("、")
            val notification = Notification.Builder(this, channelId)
                .setContentTitle("${lastReceivedCount} 件を受け取りました")
                .setContentText(namesText)
                .setStyle(Notification.BigTextStyle().bigText("$namesText\nタップすると保存先フォルダを開きます。"))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
            // 同じIDへの上書き通知では音が鳴らないことがあるため、一度消してから出す
            manager.cancel(2003)
            manager.notify(2003, notification)
        } catch (e: Exception) { }
    }
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            // 通知・画面からの停止は手動停止として扱い、手動起動するまで自動待機を再開しない
            autoSuppressed = true
            val prefs = Prefs(this)
            prefs.autoReceiveSuppressed = true
            // 常時待機中に止めたら、手動起動に切り替えて止まったままにする
            if (prefs.receiveMode == 1) prefs.receiveMode = 2
            stopSelf()
            return START_NOT_STICKY
        }
        val auto = intent?.getBooleanExtra("AUTO", false) ?: false
        // 手動起動が優先。自動起動は、手動で起動済みのときは上書きしない
        if (!running || !auto) autoStarted = auto
        if (!auto) {
            autoSuppressed = false // 手動起動は手動停止の抑制を解除する
            Prefs(this).autoReceiveSuppressed = false
        }
        startServer()
        // 自動待機はシステムに殺されても勝手に復活させない（背面で稼働し続けるため）
        return if (autoStarted) START_NOT_STICKY else START_STICKY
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
        eventListener = {
            watchHandler.removeCallbacks(watchRunnable)
            watchHandler.post(watchRunnable)
        }
        startForeground(1001, buildNotification())
        lastWatchedState = pendingState
        lastWatchedReceivedAt = lastReceivedAt
        watchHandler.post(watchRunnable)
    }

    private fun stopServer() {
        eventListener = null
        watchHandler.removeCallbacks(watchRunnable)
        cancelPendingNotification()
        clearPending()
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
                serviceName = "Narra.Files (${Build.MODEL})"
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
            .setContentTitle("Narra.Files サーバー稼働中")
            .setContentText("$url  PIN: $pin")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "停止", stopIntent).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}

class NarraHttpServer(port: Int, private val shareDir: File, private val pin: String) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        // Narra同士の送信リクエスト（受信側の許可待ち）
        if (session.method == Method.POST && session.uri == "/send-request") {
            return handleSendRequest(session)
        }
        if (session.uri == "/send-status") {
            val id = session.parameters["id"]?.firstOrNull() ?: ""
            val state = if (id.isNotEmpty() && id == FileServerService.pendingId) {
                FileServerService.pendingState
            } else "none"
            return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", state)
        }
        // アップロードは本文を読み取ってからPINを判定する（PINはmultipart本文内にあるため）
        if (session.method == Method.POST && session.uri == "/upload") {
            return handleUpload(session)
        }
        val params = session.parameters
        val givenPin = params["pin"]?.firstOrNull() ?: ""
        if (givenPin != pin) {
            return newFixedLengthResponse(
                Response.Status.OK, "text/html; charset=utf-8", pinPage()
            )
        }
        return when {
            session.uri == "/download" -> handleDownload(params["name"]?.firstOrNull() ?: "")
            else -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", mainPage())
        }
    }

    private fun pinPage(): String = """
        <!DOCTYPE html><html lang="ja"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Narra.Files</title></head><body style="font-family:sans-serif;max-width:480px;margin:40px auto;padding:0 16px">
        <h2>Narra.Files ファイル送信・受信</h2>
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
        <title>Narra.Files</title></head><body style="font-family:sans-serif;max-width:640px;margin:24px auto;padding:0 16px">
        <h2>Narra.Files ファイル送信・受信</h2>
        ${if (message.isNotEmpty()) "<p style=\"background:#e3f2fd;padding:10px;border-radius:8px\">${escapeHtml(message)}</p>" else ""}
        <h3>この端末へファイルを送る</h3>
        <form id="uploadForm">
        <input type="file" id="fileInput" multiple style="font-size:16px">
        <button type="submit" style="font-size:16px;padding:8px 16px;margin-top:8px">送信</button>
        </form>
        <p id="uploadStatus"></p>
        <script>
        document.getElementById('uploadForm').addEventListener('submit', function(e) {
          e.preventDefault();
          var input = document.getElementById('fileInput');
          var status = document.getElementById('uploadStatus');
          if (!input.files.length) { status.textContent = 'ファイルを選んでください'; return; }
          var fd = new FormData();
          fd.append('pin', '$pin');
          for (var i = 0; i < input.files.length; i++) {
            fd.append('files' + i, input.files[i]);
            fd.append('name' + i, encodeURIComponent(input.files[i].name));
          }
          status.textContent = '送信中…';
          fetch('/upload', { method: 'POST', body: fd }).then(function(r) { return r.text(); }).then(function(html) {
            document.open(); document.write(html); document.close();
          }).catch(function(err) { status.textContent = '送信に失敗しました'; });
        });
        </script>
        <h3>この端末から受け取る（Download/NarraShare）</h3>
        <ul style="list-style:none;padding:0">$rows</ul>
        ${if (files.isEmpty()) "<p>共有フォルダにファイルがありません。Download/NarraShare に入れたファイルがここに出ます。</p>" else ""}
        </body></html>
        """.trimIndent()
    }

    private fun handleSendRequest(session: IHTTPSession): Response {
        val tempFiles = HashMap<String, String>()
        return try {
            session.parseBody(tempFiles)
            val sender = session.parameters["sender"]?.firstOrNull() ?: "Narra.Files"
            val count = session.parameters["count"]?.firstOrNull()?.toIntOrNull() ?: 0
            val names = (0 until count).map { i ->
                val enc = session.parameters["name$i"]?.firstOrNull() ?: ""
                val decoded = try { java.net.URLDecoder.decode(enc, "UTF-8") } catch (e: Exception) { enc }
                val size = session.parameters["size$i"]?.firstOrNull()?.toLongOrNull() ?: 0L
                "$decoded（${formatSize(size)}）"
            }
            // 許可待ち・許可済みの受信がある間は上書きしない（上書きすると先の送信側が
            // 「none」扱いになって許可されず、進行中の受信も失敗するため）。
            // 送信側はPIN送信に切り替わる。同時到着でも片方だけが通るよう直列化する。
            val id = synchronized(FileServerService) {
                FileServerService.expireStalePending()
                if (FileServerService.pendingState == "waiting" ||
                    FileServerService.pendingState == "accepted") {
                    return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "busy")
                }
                val newId = java.util.UUID.randomUUID().toString()
                FileServerService.pendingId = newId
                FileServerService.pendingSender = sender
                FileServerService.pendingFiles = names
                FileServerService.pendingState = "waiting"
                // 期限切れ判定の基準時刻を先に更新してから見張りを起こす
                // （逆順だと、古い基準時刻で新しいリクエストが期限切れ扱いされうるため）
                FileServerService.pendingSince = System.currentTimeMillis()
                newId
            }
            FileServerService.pokeWatcher()
            newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", id)
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain; charset=utf-8", "error")
        }
    }

    private fun handleUpload(session: IHTTPSession): Response {
        val tempFiles = HashMap<String, String>()
        FileServerService.uploading = true
        return try {
            session.parseBody(tempFiles)
            val givenPin = session.parameters["pin"]?.firstOrNull() ?: ""
            val reqId = session.parameters["req"]?.firstOrNull() ?: ""
            val approved = reqId.isNotEmpty() && reqId == FileServerService.pendingId &&
                FileServerService.pendingState == "accepted"
            if (givenPin != pin && !approved) {
                return newFixedLengthResponse(
                    Response.Status.OK, "text/html; charset=utf-8", pinPage()
                )
            }
            var saved = 0
            val savedNames = mutableListOf<String>()
            // ファイルごとに一意なフィールド名（files0, files1…）で受け取る。
            // 日本語ファイル名は文字化け回避のため name0, name1… のエンコード済み名前を優先する。
            val fileKeys = tempFiles.keys.filter { it.startsWith("files") }
                .sortedBy { it.removePrefix("files").toIntOrNull() ?: 0 }
            fileKeys.forEachIndexed { position, key ->
                val tempPath = tempFiles[key] ?: return@forEachIndexed
                // NanoHTTPDは2件目以降のフィールド名に連番を付ける（files1→files11）ため、
                // 名前はキー末尾ではなく並び順の位置で対応付ける
                val encodedName = session.parameters["name$position"]?.firstOrNull()
                val rawName = encodedName?.let {
                    try { java.net.URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it }
                } ?: session.parameters[key]?.firstOrNull() ?: ""
                val name = File(rawName).name
                if (name.isEmpty()) return@forEachIndexed
                val dest = uniqueFile(shareDir, name)
                File(tempPath).inputStream().use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                saved++
                savedNames.add(name)
            }
            if (saved > 0) {
                FileServerService.lastReceivedCount = saved
                FileServerService.lastReceivedNames = savedNames.toList()
                FileServerService.lastReceivedAt = System.currentTimeMillis()
                FileServerService.pokeWatcher()
            }
            if (approved) {
                FileServerService.clearPending()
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
        } finally {
            FileServerService.uploading = false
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

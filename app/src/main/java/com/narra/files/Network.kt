package com.narra.files

import android.content.Context
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.concurrent.TimeUnit

data class Conn(
    val id: Long,
    val type: String, // smb / ftp / dav / drive / dropbox / onedrive / s3
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val pass: String,
    val path: String,
    val useTls: Boolean,
    // 追加情報。dav: "cloud" ならクラウド画面の接続（空ならネットワーク画面）。
    // s3: リージョン（host=エンドポイントURL, path=バケット名,
    //     user=アクセスキーID, pass=シークレットアクセスキー）。
    val extra: String = "",
    // ダウンロード保存先フォルダ（端末内の絶対パス）。空なら従来通り
    // 最後に開いていたローカルフォルダに保存する。
    val dlDir: String = ""
) {
    fun typeLabel(): String = when (type) {
        "smb" -> "SMB"
        "ftp" -> "FTP"
        "drive" -> "Google Drive"
        "dropbox" -> "Dropbox"
        "onedrive" -> "OneDrive"
        "s3" -> "S3互換"
        else -> "WebDAV"
    }

    // クラウド画面に属する接続か（タブ所有権の判定に使う）。
    // WebDAVは extra="cloud" のものだけクラウド扱いし、NAS等の既存WebDAVは
    // ネットワーク画面のままにする。
    fun isCloudConn(): Boolean =
        type == "drive" || type == "dropbox" || type == "onedrive" || type == "s3" ||
            (type == "dav" && extra == "cloud")
}

object ConnStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("narra_files", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Conn> {
        val raw = sp(ctx).getString("connections", "") ?: ""
        val out = mutableListOf<Conn>()
        raw.split("\n").filter { it.isNotEmpty() }.forEach { line ->
            val p = line.split("\t")
            if (p.size >= 9) {
                out.add(
                    Conn(
                        id = p[0].toLongOrNull() ?: 0L,
                        type = p[1], name = p[2], host = p[3],
                        port = p[4].toIntOrNull() ?: 0,
                        user = p[5], pass = p[6], path = p[7],
                        useTls = p[8] == "1",
                        extra = if (p.size >= 10) p[9] else "",
                        dlDir = if (p.size >= 11) p[10] else ""
                    )
                )
            }
        }
        return out
    }

    fun save(ctx: Context, list: List<Conn>) {
        val raw = list.joinToString("\n") { c ->
            listOf(
                c.id.toString(), c.type, c.name.replace("\t", " "), c.host,
                c.port.toString(), c.user, c.pass, c.path, if (c.useTls) "1" else "0",
                c.extra.replace("\t", " "), c.dlDir.replace("\t", " ")
            ).joinToString("\t")
        }
        sp(ctx).edit().putString("connections", raw).apply()
    }
}

data class RemoteEntry(val name: String, val isDir: Boolean, val size: Long, val path: String)

interface RemoteClient {
    fun list(path: String): List<RemoteEntry>
    fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean
    fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean
    fun mkdir(path: String): Boolean
    fun delete(path: String, isDir: Boolean): Boolean
    fun rename(from: String, to: String): Boolean
    fun close()
}

fun joinRemote(base: String, path: String): String {
    val b = base.trim('/')
    val p = path.trim('/')
    return when {
        b.isEmpty() -> p
        p.isEmpty() -> b
        else -> "$b/$p"
    }
}

fun parentRemote(path: String): String = path.trim('/').substringBeforeLast('/', "")

internal fun copyStream(input: java.io.InputStream, output: java.io.OutputStream, total: Long, progress: (Long, Long) -> Unit) {
    val buf = ByteArray(64 * 1024)
    var done = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        output.write(buf, 0, n)
        done += n
        progress(done, total)
    }
    output.flush()
}

// ---------------- SMB ----------------

class SmbRemoteClient(private val conn: Conn) : RemoteClient {
    private val client: SMBClient
    private val share: DiskShare
    private val baseDir: String

    init {
        try {
            if (java.security.Security.getProvider("BC") == null ||
                java.security.Security.getProvider("BC").javaClass.name.contains("android")
            ) {
                java.security.Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
            }
        } catch (e: Exception) { }
        val config = SmbConfig.builder().withMultiProtocolNegotiate(true).build()
        client = SMBClient(config)
        val connection = client.connect(conn.host, if (conn.port > 0) conn.port else 445)
        val auth = if (conn.user.isEmpty()) {
            AuthenticationContext("Guest", "".toCharArray(), "")
        } else {
            AuthenticationContext(conn.user, conn.pass.toCharArray(), "")
        }
        val session = connection.authenticate(auth)
        val shareName = conn.path.trim('/').substringBefore('/')
        baseDir = conn.path.trim('/').substringAfter('/', "")
        share = session.connectShare(shareName) as DiskShare
    }

    private fun full(path: String): String = joinRemote(baseDir, path).replace('/', '\\')

    override fun list(path: String): List<RemoteEntry> {
        val dir = full(path)
        return share.list(dir).mapNotNull { info ->
            val name = info.fileName
            if (name == "." || name == "..") return@mapNotNull null
            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            RemoteEntry(name, isDir, info.endOfFile, joinRemote(path, name))
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        val file = share.openFile(
            full(path), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null
        )
        file.use { f ->
            f.inputStream.use { input ->
                FileOutputStream(dest).use { out -> copyStream(input, out, total, progress) }
            }
        }
        return true
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        val file = share.openFile(
            full(remotePath), EnumSet.of(AccessMask.GENERIC_WRITE), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null
        )
        file.use { f ->
            f.outputStream.use { out ->
                FileInputStream(local).use { input -> copyStream(input, out, local.length(), progress) }
            }
        }
        return true
    }

    override fun mkdir(path: String): Boolean {
        share.mkdir(full(path))
        return true
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        if (isDir) share.rmdir(full(path), true) else share.rm(full(path))
        return true
    }

    override fun rename(from: String, to: String): Boolean {
        val entry = share.openFile(
            full(from), EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE, AccessMask.DELETE), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null
        )
        entry.use { it.rename(full(to), true) }
        return true
    }

    override fun close() {
        try { share.close() } catch (e: Exception) { }
        try { client.close() } catch (e: Exception) { }
    }
}


// SMB1のみの古いNAS（LinkStation等）向け。SMBJはSMB2以降専用のため、接続できない場合の代替に使う。
class JcifsRemoteClient(private val conn: Conn) : RemoteClient {
    private val ctx: jcifs.CIFSContext
    private val basePath: String = conn.path.trim('/')

    init {
        val props = java.util.Properties().apply {
            setProperty("jcifs.smb.client.minVersion", "SMB1")
            setProperty("jcifs.smb.client.maxVersion", "SMB311")
            setProperty("jcifs.smb.client.responseTimeout", "15000")
            setProperty("jcifs.smb.client.connTimeout", "10000")
            setProperty("jcifs.smb.client.soTimeout", "30000")
            setProperty("jcifs.smb.client.dfs.disabled", "true")
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
        }
        val base = jcifs.context.BaseContext(jcifs.config.PropertyConfiguration(props))
        ctx = if (conn.user.isEmpty()) {
            base.withAnonymousCredentials()
        } else {
            base.withCredentials(jcifs.smb.NtlmPasswordAuthenticator("", conn.user, conn.pass))
        }
    }

    private fun encodeSeg(seg: String): String =
        java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")

    private fun url(path: String): String {
        val joined = joinRemote(basePath, path)
        val portPart = if (conn.port > 0 && conn.port != 445) ":${conn.port}" else ""
        if (joined.isEmpty()) return "smb://${conn.host}$portPart/"
        val encoded = joined.split('/').joinToString("/") { encodeSeg(it) }
        return "smb://${conn.host}$portPart/$encoded"
    }

    private fun smbFile(path: String): jcifs.smb.SmbFile = jcifs.smb.SmbFile(url(path), ctx)

    private fun dirFile(path: String): jcifs.smb.SmbFile {
        // jcifs-ngはフォルダのURL末尾にスラッシュがないと一覧取得で例外になる
        val u = url(path)
        return jcifs.smb.SmbFile(if (u.endsWith("/")) u else "$u/", ctx)
    }

    override fun list(path: String): List<RemoteEntry> {
        val files = dirFile(path).listFiles() ?: return emptyList()
        val atRoot = joinRemote(basePath, path).isEmpty()
        return files.mapNotNull { f ->
            val name = f.name.trimEnd('/')
            if (name.isEmpty() || name == "." || name == "..") return@mapNotNull null
            if (atRoot && name.endsWith("$")) return@mapNotNull null
            val isDir = try { f.isDirectory } catch (e: Exception) { atRoot }
            val size = try { f.length() } catch (e: Exception) { 0L }
            RemoteEntry(name, isDir, size, joinRemote(path, name))
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        smbFile(path).inputStream.use { input ->
            FileOutputStream(dest).use { out -> copyStream(input, out, total, progress) }
        }
        return true
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        smbFile(remotePath).outputStream.use { out ->
            FileInputStream(local).use { input -> copyStream(input, out, local.length(), progress) }
        }
        return true
    }

    override fun mkdir(path: String): Boolean {
        smbFile(path).mkdirs()
        return true
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        deleteRecursive(smbFile(path))
        return true
    }

    private fun deleteRecursive(f: jcifs.smb.SmbFile) {
        if (f.isDirectory) {
            val dir = if (f.url.toString().endsWith("/")) f
                else jcifs.smb.SmbFile(f.url.toString() + "/", ctx)
            dir.listFiles()?.forEach { deleteRecursive(it) }
            dir.delete()
        } else {
            f.delete()
        }
    }

    override fun rename(from: String, to: String): Boolean {
        smbFile(from).renameTo(smbFile(to))
        return true
    }

    override fun close() { }
}

// ---------------- FTP ----------------

class FtpRemoteClient(private val conn: Conn) : RemoteClient {
    private val ftp = FTPClient()
    private val baseDir: String = conn.path.trim('/')

    init {
        ftp.controlEncoding = "UTF-8"
        ftp.connectTimeout = 15000
        ftp.connect(conn.host, if (conn.port > 0) conn.port else 21)
        val ok = if (conn.user.isEmpty()) ftp.login("anonymous", "narra@local")
        else ftp.login(conn.user, conn.pass)
        if (!ok) throw IllegalStateException("FTPログインに失敗しました")
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
    }

    private fun full(path: String): String = "/" + joinRemote(baseDir, path)

    override fun list(path: String): List<RemoteEntry> {
        val files = ftp.listFiles(full(path)) ?: return emptyList()
        return files.mapNotNull { f ->
            if (f.name == "." || f.name == "..") return@mapNotNull null
            RemoteEntry(f.name, f.isDirectory, f.size, joinRemote(path, f.name))
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        val input = ftp.retrieveFileStream(full(path)) ?: return false
        input.use { ins ->
            FileOutputStream(dest).use { out -> copyStream(ins, out, total, progress) }
        }
        return ftp.completePendingCommand()
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        FileInputStream(local).use { input ->
            val counting = CountingInputStream(input) { done -> progress(done, local.length()) }
            return ftp.storeFile(full(remotePath), counting)
        }
    }

    override fun mkdir(path: String): Boolean = ftp.makeDirectory(full(path))

    override fun delete(path: String, isDir: Boolean): Boolean {
        if (!isDir) return ftp.deleteFile(full(path))
        list(path).forEach { child -> delete(child.path, child.isDir) }
        return ftp.removeDirectory(full(path))
    }

    override fun rename(from: String, to: String): Boolean = ftp.rename(full(from), full(to))

    override fun close() {
        try { if (ftp.isConnected) { ftp.logout(); ftp.disconnect() } } catch (e: Exception) { }
    }
}

class CountingInputStream(
    private val input: java.io.InputStream,
    private val onRead: (Long) -> Unit
) : java.io.InputStream() {
    private var done = 0L
    override fun read(): Int {
        val b = input.read()
        if (b >= 0) { done++; onRead(done) }
        return b
    }
    override fun read(buf: ByteArray, off: Int, len: Int): Int {
        val n = input.read(buf, off, len)
        if (n > 0) { done += n; onRead(done) }
        return n
    }
    override fun close() { input.close() }
}

// ---------------- WebDAV ----------------

class DavRemoteClient(private val conn: Conn) : RemoteClient {
    private val http: OkHttpClient
    private val baseUrl: String

    init {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
        if (conn.user.isNotEmpty()) {
            builder.authenticator { _, response ->
                response.request.newBuilder()
                    .header("Authorization", Credentials.basic(conn.user, conn.pass))
                    .build()
            }
        }
        http = builder.build()
        val scheme = if (conn.useTls) "https" else "http"
        val port = if (conn.port > 0) conn.port else if (conn.useTls) 443 else 80
        baseUrl = "$scheme://${conn.host}:$port/" + conn.path.trim('/')
    }

    private fun encodePath(path: String): String =
        path.trim('/').split('/').filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun url(path: String): String {
        val enc = encodePath(path)
        return if (enc.isEmpty()) baseUrl.trimEnd('/') + "/" else baseUrl.trimEnd('/') + "/" + enc
    }

    override fun list(path: String): List<RemoteEntry> {
        val body = """<?xml version="1.0"?><propfind xmlns="DAV:"><prop><displayname/><resourcetype/><getcontentlength/></prop></propfind>"""
            .toRequestBody("application/xml".toMediaType())
        val req = Request.Builder().url(url(path)).method("PROPFIND", body).header("Depth", "1").build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("WebDAV一覧取得に失敗しました (${res.code})")
            val text = res.body?.string() ?: return emptyList()
            return parsePropfind(text, path)
        }
    }

    private fun parsePropfind(xml: String, reqPath: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(xml.reader())
        var inResponse = false
        var href = ""
        var displayName = ""
        var isCollection = false
        var length = 0L
        var currentTag = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name ?: ""
                    when (currentTag) {
                        "response" -> { inResponse = true; href = ""; displayName = ""; isCollection = false; length = 0L }
                        "collection" -> isCollection = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inResponse) {
                        val t = parser.text?.trim() ?: ""
                        when (currentTag) {
                            "href" -> href = t
                            "displayname" -> displayName = t
                            "getcontentlength" -> length = t.toLongOrNull() ?: 0L
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if ((parser.name ?: "") == "response" && inResponse) {
                        inResponse = false
                        val decoded = try { URLDecoder.decode(href, "UTF-8") } catch (e: Exception) { href }
                        val name = displayName.ifEmpty {
                            decoded.trim('/').substringAfterLast('/')
                        }
                        val entryPath = joinRemote(reqPath, name)
                        val selfPath = "/" + joinRemote(conn.path, reqPath).trim('/')
                        val hrefPath = decoded.trim('/')
                        if (name.isNotEmpty() && hrefPath != selfPath.trim('/')) {
                            out.add(RemoteEntry(name, isCollection, length, entryPath))
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        val req = Request.Builder().url(url(path)).get().build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return false
            val body = res.body ?: return false
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out -> copyStream(input, out, total, progress) }
            }
        }
        return true
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        val body = local.asRequestBody("application/octet-stream".toMediaType())
        val req = Request.Builder().url(url(remotePath)).put(body).build()
        http.newCall(req).execute().use { res ->
            progress(local.length(), local.length())
            return res.isSuccessful
        }
    }

    override fun mkdir(path: String): Boolean {
        val req = Request.Builder().url(url(path)).method("MKCOL", ByteArray(0).toRequestBody(null)).build()
        http.newCall(req).execute().use { return it.isSuccessful }
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        val req = Request.Builder().url(url(path)).delete().build()
        http.newCall(req).execute().use { return it.isSuccessful }
    }

    override fun rename(from: String, to: String): Boolean {
        val req = Request.Builder().url(url(from)).method("MOVE", ByteArray(0).toRequestBody(null))
            .header("Destination", url(to)).build()
        http.newCall(req).execute().use { return it.isSuccessful }
    }

    override fun close() { }
}

fun createRemoteClient(conn: Conn): RemoteClient = when (conn.type) {
    "smb" -> try {
        val client = SmbRemoteClient(conn)
        client.list("")
        client
    } catch (e: Throwable) {
        // SMB1のみのNASや匿名セッション必須のサーバー向けにjcifs-ngで再試行する
        val fallback = JcifsRemoteClient(conn)
        fallback.list("")
        fallback
    }
    "ftp" -> FtpRemoteClient(conn)
    "drive" -> DriveRemoteClient()
    "dropbox" -> DropboxRemoteClient(conn.id)
    "onedrive" -> OneDriveRemoteClient(conn.id)
    "s3" -> S3RemoteClient(conn)
    else -> DavRemoteClient(conn)
}

// ---------------- LAN検索 ----------------

data class FoundService(
    val ip: String,
    val hostname: String,
    val smbShares: List<String>,
    val smbFound: Boolean,
    val smbNeedsAuth: Boolean,
    val ftp: Boolean,
    val webdav: Boolean,
    val webdavTls: Boolean,
    val webdavPort: Int,
    val httpOpen: Boolean = false,
    val httpsOpen: Boolean = false
) {
    fun hasFileService(): Boolean = smbFound || ftp || webdav
}

object LanDiscovery {

    fun localSubnet(): Pair<String, String>? = localSubnets().firstOrNull()

    // Wi-Fi等のLAN側インターフェースを優先し、VPN(tun/ppp)やモバイル回線は後回しにする。
    // VPNが有効だと先頭のIPv4がVPN側になり、Wi-Fi側のネットワークを検索できないことがある。
    fun localSubnets(): List<Pair<String, String>> {
        val candidates = mutableListOf<Triple<Int, String, String>>()
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap") -> 0
                    name.startsWith("tun") || name.startsWith("ppp") -> 3
                    name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") -> 4
                    else -> 1
                }
                for (addr in ni.interfaceAddresses) {
                    val inet = addr.address
                    if (inet is java.net.Inet4Address && !inet.isLoopbackAddress && inet.isSiteLocalAddress) {
                        val ip = inet.hostAddress ?: continue
                        val prefix = ip.substringBeforeLast('.')
                        candidates.add(Triple(priority, ip, prefix))
                    }
                }
            }
        } catch (e: Exception) { }
        return candidates.sortedBy { it.first }
            .map { it.second to it.third }
            .distinctBy { it.second }
            .take(3)
    }

    // NetBIOSのブロードキャストに応答する端末を集める（ES等が使う発見方法）。
    // TCPポートが遅い/閉じていても、共有を持つ端末を見つけられることがある。
    private fun netbiosDiscover(prefix: String): Set<String> {
        val found = mutableSetOf<String>()
        var socket: java.net.DatagramSocket? = null
        try {
            // NBSTAT query for "*" (wildcard name)
            val packet = byteArrayOf(
                0x82.toByte(), 0x28, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x20,
                0x43, 0x4B, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x00, 0x00, 0x21, 0x00, 0x01
            )
            socket = java.net.DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 300
            for (dest in listOf("$prefix.255", "255.255.255.255")) {
                try {
                    val addr = java.net.InetAddress.getByName(dest)
                    socket.send(java.net.DatagramPacket(packet, packet.size, addr, 137))
                } catch (e: Exception) { }
            }
            val buf = ByteArray(1024)
            val deadline = System.currentTimeMillis() + 1800
            while (System.currentTimeMillis() < deadline) {
                try {
                    val dp = java.net.DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val ip = dp.address?.hostAddress
                    if (ip != null && ip.startsWith("$prefix.")) found.add(ip)
                } catch (e: java.net.SocketTimeoutException) { }
            }
        } catch (e: Exception) { } finally {
            try { socket?.close() } catch (e: Exception) { }
        }
        return found
    }

    private fun portOpen(ip: String, port: Int, timeoutMs: Int = 700): Boolean {
        return try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (e: Exception) { false }
    }

    fun enumerateSmbShares(ip: String, user: String, pass: String): List<String>? {
        return try {
            val props = java.util.Properties().apply {
                setProperty("jcifs.smb.client.responseTimeout", "4000")
                setProperty("jcifs.smb.client.connTimeout", "4000")
                setProperty("jcifs.smb.client.soTimeout", "5000")
                setProperty("jcifs.smb.client.dfs.disabled", "true")
            }
            val base = jcifs.context.BaseContext(jcifs.config.PropertyConfiguration(props))
            val ctx = if (user.isEmpty()) {
                base.withAnonymousCredentials()
            } else {
                base.withCredentials(jcifs.smb.NtlmPasswordAuthenticator("", user, pass))
            }
            val root = jcifs.smb.SmbFile("smb://$ip/", ctx)
            val files = root.listFiles() ?: return emptyList()
            files.map { it.name.trimEnd('/') }
                .filter { it.isNotEmpty() && !it.endsWith("$") }
                .sorted()
        } catch (e: Throwable) {
            // ライブラリ側のError（クラス不足等）でもアプリを落とさない
            null
        }
    }

    private fun checkWebDav(ip: String, port: Int, tls: Boolean): Boolean {
        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .build()
            val scheme = if (tls) "https" else "http"
            val req = Request.Builder().url("$scheme://$ip:$port/")
                .method("OPTIONS", ByteArray(0).toRequestBody(null)).build()
            val optionsHit = client.newCall(req).execute().use { res ->
                res.header("DAV") != null || (res.header("Allow")?.contains("PROPFIND") == true) ||
                    (res.code == 401 && res.header("WWW-Authenticate") != null)
            }
            if (optionsHit) return true
            // 認証必須サーバーはOPTIONSにDAVヘッダーを付けないことがあるため、PROPFINDでも確認する
            val pf = Request.Builder().url("$scheme://$ip:$port/")
                .method("PROPFIND", ByteArray(0).toRequestBody(null)).header("Depth", "0").build()
            client.newCall(pf).execute().use { res ->
                res.code == 207 || res.header("DAV") != null ||
                    (res.code == 401 && res.header("WWW-Authenticate") != null)
            }
        } catch (e: Exception) { false }
    }

    fun scan(progress: (String) -> Unit): List<FoundService> {
        val subnets = localSubnets()
        if (subnets.isEmpty()) return emptyList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(64)
        val results = java.util.Collections.synchronizedList(mutableListOf<FoundService>())
        val futures = mutableListOf<java.util.concurrent.Future<*>>()
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val total = subnets.size * 253
        for ((ownIp, prefix) in subnets) {
        val nbHosts = netbiosDiscover(prefix)
        for (i in 1..254) {
            val ip = "$prefix.$i"
            if (ip == ownIp) continue
            futures.add(pool.submit {
                val smb445 = portOpen(ip, 445)
                val smb139 = if (smb445) true else portOpen(ip, 139)
                val smb = smb445 || smb139 || nbHosts.contains(ip)
                val ftp = portOpen(ip, 21)
                val http = portOpen(ip, 80)
                val https = portOpen(ip, 443)
                if (smb || ftp || http || https) {
                    var shares: List<String> = emptyList()
                    var needsAuth = false
                    if (smb) {
                        val found = enumerateSmbShares(ip, "", "")
                        if (found == null) needsAuth = true else shares = found
                    }
                    var dav = false
                    var davTls = false
                    var davPort = 0
                    if (http && checkWebDav(ip, 80, false)) { dav = true; davPort = 80 }
                    if (!dav && https && checkWebDav(ip, 443, true)) { dav = true; davTls = true; davPort = 443 }
                    val hostname = try {
                        val name = java.net.InetAddress.getByName(ip).canonicalHostName
                        if (name == ip) "" else name
                    } catch (e: Exception) { "" }
                    results.add(
                        FoundService(
                            ip = ip, hostname = hostname,
                            smbShares = shares, smbFound = smb, smbNeedsAuth = needsAuth,
                            ftp = ftp, webdav = dav, webdavTls = davTls, webdavPort = davPort,
                            httpOpen = http, httpsOpen = https
                        )
                    )
                }
                val d = done.incrementAndGet()
                if (d % 16 == 0) progress("LANを検索中… $d / $total")
            })
        }
        }
        futures.forEach { try { it.get() } catch (e: Exception) { } }
        pool.shutdown()
        return results.distinctBy { it.ip }.sortedWith(
            compareBy({ it.ip.substringBeforeLast('.') }, { it.ip.substringAfterLast('.').toIntOrNull() ?: 0 })
        )
    }
}

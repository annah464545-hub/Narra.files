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
    val type: String, // smb / ftp / dav
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val pass: String,
    val path: String,
    val useTls: Boolean
) {
    fun typeLabel(): String = when (type) {
        "smb" -> "SMB"
        "ftp" -> "FTP"
        else -> "WebDAV"
    }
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
                        useTls = p[8] == "1"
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
                c.port.toString(), c.user, c.pass, c.path, if (c.useTls) "1" else "0"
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

private fun copyStream(input: java.io.InputStream, output: java.io.OutputStream, total: Long, progress: (Long, Long) -> Unit) {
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
    "smb" -> SmbRemoteClient(conn)
    "ftp" -> FtpRemoteClient(conn)
    else -> DavRemoteClient(conn)
}

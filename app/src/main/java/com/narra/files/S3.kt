package com.narra.files

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// S3互換ストレージ連携（v0.18.0で追加予定、未pushの準備版）
// AWS Signature Version 4 で署名し、path-style（エンドポイント/バケット/キー）でアクセスする。
// Backblaze B2 / Wasabi / Cloudflare R2 / MinIO 等を想定。SDKは使わずOkHttpで直接APIを叩く。
// 接続情報の格納: Conn.host=エンドポイントURL, Conn.path=バケット名,
//   Conn.user=アクセスキーID, Conn.pass=シークレットアクセスキー, Conn.extra=リージョン。
// シークレットは端末内のアプリ専用領域（SharedPreferences）にのみ保存し、ログには出さない。
// アップロードは単一PUTのみ（マルチパート未対応）。S3の単一PUT上限は5GBだが、
// 実用上は数百MB程度までを想定する。削除は完全削除（バージョン管理有効時のみ復元可能）。

object S3Signer {
    private const val HEX = "0123456789abcdef"

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun hmac(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    // RFC3986の非予約文字以外を %XX（大文字）にする。S3のURIエンコード規則。
    fun uriEncode(value: String, encodeSlash: Boolean = true): String {
        val sb = StringBuilder()
        for (b in value.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt().toChar()
            val unreserved = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~'
            if (unreserved || (!encodeSlash && c == '/')) {
                sb.append(c)
            } else {
                val v = b.toInt() and 0xFF
                sb.append('%').append(HEX[v shr 4]).append(HEX[v and 0x0F])
            }
        }
        return sb.toString()
    }

    fun canonicalQuery(params: List<Pair<String, String>>): String =
        params.map { uriEncode(it.first) to uriEncode(it.second) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }

    /**
     * Authorizationヘッダー値を組み立てる。
     * headers は小文字化済みのヘッダー名→値（host を含むこと）。
     */
    fun authorization(
        method: String,
        canonicalUri: String,
        queryParams: List<Pair<String, String>>,
        headers: Map<String, String>,
        payloadHash: String,
        accessKey: String,
        secretKey: String,
        region: String,
        service: String,
        amzDate: String
    ): String {
        val sortedHeaders = headers.entries.sortedBy { it.key }
        val canonicalHeaders = sortedHeaders.joinToString("") { "${it.key}:${it.value.trim()}\n" }
        val signedHeaders = sortedHeaders.joinToString(";") { it.key }
        val canonicalRequest = listOf(
            method,
            canonicalUri,
            canonicalQuery(queryParams),
            canonicalHeaders,
            signedHeaders,
            payloadHash
        ).joinToString("\n")
        val dateStamp = amzDate.substring(0, 8)
        val scope = "$dateStamp/$region/$service/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8))
        ).joinToString("\n")
        val kDate = hmac("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
        val kRegion = hmac(kDate, region)
        val kService = hmac(kRegion, service)
        val kSigning = hmac(kService, "aws4_request")
        val signature = hmac(kSigning, stringToSign).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"
    }
}

class S3RemoteClient(private val conn: Conn) : RemoteClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    // エンドポイントを scheme://host[:port][/prefix] に分解する
    private val endpoint: URI = run {
        var raw = conn.host.trim().trimEnd('/')
        if (!raw.contains("://")) raw = "https://$raw"
        URI(raw)
    }
    private val bucket: String = conn.path.trim('/')
    private val region: String = conn.extra.trim().ifEmpty { "us-east-1" }

    init {
        require(!endpoint.host.isNullOrEmpty()) { "エンドポイントURLが正しくありません" }
        require(bucket.isNotEmpty()) { "バケット名が入力されていません" }
        require(conn.user.isNotEmpty() && conn.pass.isNotEmpty()) {
            "アクセスキーIDとシークレットアクセスキーを入力してください"
        }
    }
    private val prefix: String = (endpoint.path ?: "").trim('/')

    private fun amzDateNow(): String {
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    // path-styleの正規URI: /[prefix/]bucket[/key]（各セグメントをエンコード）
    private fun canonicalUri(key: String): String {
        val parts = mutableListOf<String>()
        if (prefix.isNotEmpty()) parts.addAll(prefix.split('/'))
        parts.add(bucket)
        if (key.isNotEmpty()) parts.addAll(key.trim('/').split('/').filter { it.isNotEmpty() })
        var uri = "/" + parts.joinToString("/") { S3Signer.uriEncode(it) }
        // フォルダマーカー（末尾スラッシュのキー）はスラッシュを保つ
        if (key.length > 1 && key.endsWith("/")) uri += "/"
        return uri
    }

    private fun hostHeader(): String {
        val port = endpoint.port
        val defaultPort = if (endpoint.scheme == "https") 443 else 80
        return if (port > 0 && port != defaultPort) "${endpoint.host}:$port" else endpoint.host
    }

    /**
     * 署名付きリクエストを実行する。body がある場合は payloadHash に対応する内容であること。
     * 失敗時はS3のエラーコードを含めて例外を投げる（シークレットは含めない）。
     */
    private fun execute(
        method: String,
        key: String,
        query: List<Pair<String, String>> = emptyList(),
        body: RequestBody? = null,
        payloadHash: String = EMPTY_HASH,
        extraHeaders: Map<String, String> = emptyMap()
    ): okhttp3.Response {
        val amzDate = amzDateNow()
        val uri = canonicalUri(key)
        val headers = mutableMapOf(
            "host" to hostHeader(),
            "x-amz-content-sha256" to payloadHash,
            "x-amz-date" to amzDate
        )
        headers.putAll(extraHeaders)
        val authorization = S3Signer.authorization(
            method = method,
            canonicalUri = uri,
            queryParams = query,
            headers = headers,
            payloadHash = payloadHash,
            accessKey = conn.user,
            secretKey = conn.pass,
            region = region,
            service = "s3",
            amzDate = amzDate
        )
        val queryString = S3Signer.canonicalQuery(query)
        // 署名した正規URI/クエリをそのまま送るため encodedPath/encodedQuery で組み立てる
        // （文字列URLだとOkHttpの正規化で署名と食い違う恐れがある）
        val urlBuilder = HttpUrl.Builder()
            .scheme(endpoint.scheme)
            .host(endpoint.host)
            .encodedPath(uri)
        if (endpoint.port > 0) urlBuilder.port(endpoint.port)
        if (queryString.isNotEmpty()) urlBuilder.encodedQuery(queryString)
        val url = urlBuilder.build()
        val builder = Request.Builder().url(url)
            .header("Authorization", authorization)
            .header("x-amz-content-sha256", payloadHash)
            .header("x-amz-date", amzDate)
        extraHeaders.forEach { (name, value) -> builder.header(name, value) }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            "PUT" -> builder.put(body ?: ByteArray(0).toRequestBody(null))
            else -> builder.method(method, body)
        }
        val res = http.newCall(builder.build()).execute()
        if (!res.isSuccessful) {
            val text = try { res.body?.string() ?: "" } catch (e: Exception) { "" }
            val code = res.code
            res.close()
            throw IllegalStateException("S3の操作に失敗しました ($code) ${s3ErrorSummary(text)}".trim())
        }
        return res
    }

    private fun s3ErrorSummary(xml: String): String {
        val code = Regex("<Code>([^<]*)</Code>").find(xml)?.groupValues?.get(1) ?: return ""
        val message = Regex("<Message>([^<]*)</Message>").find(xml)?.groupValues?.get(1) ?: ""
        return if (message.isEmpty()) code else "$code: $message"
    }

    private data class ListPage(
        val prefixes: List<String>,
        val objects: List<Pair<String, Long>>,
        val nextToken: String?
    )

    private fun listPage(prefixKey: String, delimiter: Boolean, token: String?): ListPage {
        val query = mutableListOf(
            "list-type" to "2",
            "prefix" to prefixKey
        )
        if (delimiter) query.add("delimiter" to "/")
        if (!token.isNullOrEmpty()) query.add("continuation-token" to token)
        execute("GET", "", query).use { res ->
            val text = res.body?.string() ?: return ListPage(emptyList(), emptyList(), null)
            return parseList(text)
        }
    }

    private fun parseList(xml: String): ListPage {
        val prefixes = mutableListOf<String>()
        val objects = mutableListOf<Pair<String, Long>>()
        var nextToken: String? = null
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(xml.reader())
        var inCommonPrefixes = false
        var inContents = false
        var currentTag = ""
        var key = ""
        var size = 0L
        var prefixChunk = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name ?: ""
                    when (currentTag) {
                        "CommonPrefixes" -> { inCommonPrefixes = true; prefixChunk = false }
                        "Contents" -> { inContents = true; key = ""; size = 0L }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text ?: ""
                    when {
                        inCommonPrefixes && currentTag == "Prefix" -> {
                            if (prefixes.isEmpty() || !prefixChunk) prefixes.add(t) else prefixes[prefixes.lastIndex] += t
                            prefixChunk = true
                        }
                        inContents && currentTag == "Key" -> key += t
                        inContents && currentTag == "Size" -> size = t.trim().toLongOrNull() ?: 0L
                        currentTag == "NextContinuationToken" -> nextToken = (nextToken ?: "") + t.trim()
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name ?: "") {
                        "CommonPrefixes" -> inCommonPrefixes = false
                        "Contents" -> {
                            inContents = false
                            if (key.isNotEmpty()) objects.add(key to size)
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return ListPage(prefixes, objects, nextToken)
    }

    // フォルダ配下の全キーを列挙する（削除・名前変更用）
    private fun listAllKeys(prefixKey: String): List<String> {
        val out = mutableListOf<String>()
        var token: String? = null
        while (true) {
            val page = listPage(prefixKey, delimiter = false, token = token)
            out.addAll(page.objects.map { it.first })
            token = page.nextToken
            if (token.isNullOrEmpty()) break
        }
        return out
    }

    override fun list(path: String): List<RemoteEntry> {
        val clean = path.trim('/')
        val prefixKey = if (clean.isEmpty()) "" else "$clean/"
        val out = mutableListOf<RemoteEntry>()
        val seenDirs = mutableSetOf<String>()
        var token: String? = null
        while (true) {
            val page = listPage(prefixKey, delimiter = true, token = token)
            for (p in page.prefixes) {
                val name = p.removePrefix(prefixKey).trim('/')
                if (name.isNotEmpty() && seenDirs.add(name)) {
                    out.add(RemoteEntry(name, true, 0L, joinRemote(clean, name)))
                }
            }
            for ((key, size) in page.objects) {
                if (key == prefixKey) continue // フォルダ自身のマーカー
                val name = key.removePrefix(prefixKey)
                if (name.isEmpty() || name.contains('/')) continue
                out.add(RemoteEntry(name, false, size, joinRemote(clean, name)))
            }
            token = page.nextToken
            if (token.isNullOrEmpty()) break
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        return try {
            execute("GET", path.trim('/')).use { res ->
                val body = res.body ?: return false
                body.byteStream().use { input ->
                    FileOutputStream(dest).use { out -> copyStream(input, out, total, progress) }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        return try {
            val hash = S3Signer.sha256Hex(local)
            val body = local.asRequestBody("application/octet-stream".toMediaType())
            execute("PUT", remotePath.trim('/'), body = body, payloadHash = hash).use { }
            progress(local.length(), local.length())
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun mkdir(path: String): Boolean {
        return try {
            val key = path.trim('/') + "/"
            execute("PUT", key, body = ByteArray(0).toRequestBody(null)).use { }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun deleteKey(key: String) {
        execute("DELETE", key).use { }
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        return try {
            val clean = path.trim('/')
            if (isDir) {
                // 配下をすべて消してからフォルダマーカーを消す
                for (key in listAllKeys("$clean/")) deleteKey(key)
                try { deleteKey("$clean/") } catch (e: Exception) { }
            } else {
                deleteKey(clean)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun copyKey(fromKey: String, toKey: String) {
        // x-amz-copy-source は /バケット/キー（エンコード済み）。署名対象ヘッダーに含める。
        val source = "/" + S3Signer.uriEncode(bucket) + "/" +
            fromKey.split('/').joinToString("/") { S3Signer.uriEncode(it) }
        execute(
            "PUT", toKey,
            body = ByteArray(0).toRequestBody(null),
            extraHeaders = mapOf("x-amz-copy-source" to source)
        ).use { res ->
            // CopyObjectはHTTP 200でも本文にエラーが入ることがある
            val text = res.body?.string() ?: ""
            if (text.contains("<Error>")) {
                throw IllegalStateException("S3のコピーに失敗しました ${s3ErrorSummary(text)}".trim())
            }
        }
    }

    override fun rename(from: String, to: String): Boolean {
        return try {
            val fromClean = from.trim('/')
            val toClean = to.trim('/')
            val keys = listAllKeys("$fromClean/")
            if (keys.isEmpty()) {
                // 単一ファイルとしてコピー＋削除
                copyKey(fromClean, toClean)
                deleteKey(fromClean)
            } else {
                for (key in keys) {
                    copyKey(key, toClean + key.removePrefix(fromClean))
                }
                for (key in keys) deleteKey(key)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun close() { }

    companion object {
        // 空ペイロードのSHA-256
        private const val EMPTY_HASH =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
}

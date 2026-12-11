package com.narra.files

import android.content.Context
import android.webkit.MimeTypeMap
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

// Google Drive連携（v0.16.0で追加予定、未pushの準備版）
// 認可はGoogle Identity ServicesのAuthorizationClient（play-services-auth）。
// Androidクライアント（パッケージ名+署名SHA-1）で識別されるため、
// クライアントシークレットはアプリに含めない。アクセストークンはメモリ内のみ保持する。

object DriveSession {
    // Drive全体を見られるスコープ。アプリ作成ファイルのみに絞る場合は
    // "https://www.googleapis.com/auth/drive.file" に差し替える（この1行だけ）。
    const val SCOPE = "https://www.googleapis.com/auth/drive"

    @Volatile var appContext: Context? = null
    @Volatile var accessToken: String? = null

    fun authorizationRequest(): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .build()

    // 画面なしでトークンを再取得する（同意済みの場合のみ成功する）。
    // 作業スレッドから呼ぶこと。画面が必要な場合はnullを返す。
    fun refreshTokenBlocking(): String? {
        val ctx = appContext ?: return null
        return try {
            val result = Tasks.await(
                Identity.getAuthorizationClient(ctx).authorize(authorizationRequest()),
                30, TimeUnit.SECONDS
            )
            if (result.hasResolution()) null else result.accessToken?.also { accessToken = it }
        } catch (e: Exception) {
            null
        }
    }
}

class DriveRemoteClient : RemoteClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    // パス（""=ルート、"フォルダ/ファイル"）→ DriveのfileId の対応表
    private val idCache = mutableMapOf("" to "root")
    private val mimeCache = mutableMapOf<String, String>()

    private fun token(): String =
        DriveSession.accessToken ?: DriveSession.refreshTokenBlocking()
        ?: throw IllegalStateException("Google Driveの認可が必要です。接続を選び直してください")

    private fun execute(reqBuilder: Request.Builder): okhttp3.Response {
        val res = http.newCall(reqBuilder.header("Authorization", "Bearer ${token()}").build()).execute()
        if (res.code == 401) {
            res.close()
            DriveSession.accessToken = null
            val fresh = DriveSession.refreshTokenBlocking()
                ?: throw IllegalStateException("Google Driveの認可の期限が切れました。接続を選び直してください")
            return http.newCall(reqBuilder.header("Authorization", "Bearer $fresh").build()).execute()
        }
        return res
    }

    private fun listUrl(parentId: String, name: String?, pageToken: String?): String {
        val q = StringBuilder()
        q.append("'").append(parentId).append("' in parents and trashed = false")
        if (name != null) {
            q.append(" and name = '").append(escapeQueryValue(name)).append("'")
        }
        val builder = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q.toString())
            .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size)")
            .addQueryParameter("pageSize", "1000")
            .addQueryParameter("orderBy", "folder,name")
        if (pageToken != null) builder.addQueryParameter("pageToken", pageToken)
        return builder.build().toString()
    }

    private fun fetchChildren(parentId: String, name: String? = null): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var pageToken: String? = null
        do {
            val req = Request.Builder().url(listUrl(parentId, name, pageToken)).get()
            execute(req).use { res ->
                if (!res.isSuccessful) throw IllegalStateException("Google Driveの一覧取得に失敗しました (${res.code})")
                val json = JSONObject(res.body?.string() ?: "{}")
                val files: JSONArray = json.optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) out.add(files.getJSONObject(i))
                pageToken = json.optString("nextPageToken").ifEmpty { null }
            }
        } while (pageToken != null)
        return out
    }

    // パスをDriveのfileIdに解決する。見つからなければnull。
    private fun resolveId(path: String): String? {
        val clean = path.trim('/')
        idCache[clean]?.let { return it }
        val segments = clean.split('/').filter { it.isNotEmpty() }
        var parentId = "root"
        var current = ""
        for (seg in segments) {
            current = if (current.isEmpty()) seg else "$current/$seg"
            val cached = idCache[current]
            if (cached != null) {
                parentId = cached
                continue
            }
            val hit = fetchChildren(parentId, seg).firstOrNull() ?: return null
            parentId = hit.getString("id")
            idCache[current] = parentId
            mimeCache[parentId] = hit.optString("mimeType")
        }
        return parentId
    }

    override fun list(path: String): List<RemoteEntry> {
        val folderId = resolveId(path)
            ?: throw IllegalStateException("フォルダが見つかりません: $path")
        val clean = path.trim('/')
        return fetchChildren(folderId).map { f ->
            val name = f.getString("name")
            val mime = f.optString("mimeType")
            val id = f.getString("id")
            val entryPath = joinRemote(clean, name)
            idCache[entryPath] = id
            mimeCache[id] = mime
            RemoteEntry(
                name = name,
                isDir = mime == FOLDER_MIME,
                size = f.optString("size").toLongOrNull() ?: 0L,
                path = entryPath
            )
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        val id = resolveId(path) ?: return false
        var mime = mimeCache[id] ?: ""
        if (mime.isEmpty()) {
            val metaUrl = "https://www.googleapis.com/drive/v3/files/$id".toHttpUrl().newBuilder()
                .addQueryParameter("fields", "mimeType").build()
            execute(Request.Builder().url(metaUrl).get()).use { res ->
                if (res.isSuccessful) {
                    mime = JSONObject(res.body?.string() ?: "{}").optString("mimeType")
                    mimeCache[id] = mime
                }
            }
        }
        if (mime.startsWith("application/vnd.google-apps.") && mime != FOLDER_MIME) {
            // Googleドキュメント等の独自形式はエクスポート変換が必要なためv1では未対応
            throw IllegalStateException("Googleドキュメント形式のファイルはまだダウンロードできません")
        }
        val url = "https://www.googleapis.com/drive/v3/files/$id".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media").build()
        execute(Request.Builder().url(url).get()).use { res ->
            if (!res.isSuccessful) return false
            val body = res.body ?: return false
            val totalBytes = if (total > 0) total else body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, totalBytes)
                    }
                    out.flush()
                }
            }
        }
        return true
    }

    override fun upload(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        val clean = remotePath.trim('/')
        val parentPath = parentRemote(clean)
        val name = clean.substringAfterLast('/')
        val parentId = resolveId(parentPath) ?: return false
        val existingId = resolveId(clean)
        val mime = guessMime(name)

        val metadata = JSONObject().apply {
            put("name", name)
            if (existingId == null) {
                put("parents", JSONArray().put(parentId))
                // 形式を付けないとDrive側でプレビューできないファイルになるため、拡張子から判定する
                put("mimeType", mime)
            }
        }
        val startUrl = if (existingId == null) {
            "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable"
        } else {
            "https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=resumable"
        }
        val startReq = Request.Builder().url(startUrl)
            .header("X-Upload-Content-Length", local.length().toString())
            .header("X-Upload-Content-Type", mime)
        if (existingId == null) {
            startReq.post(metadata.toString().toRequestBody(JSON_MEDIA))
        } else {
            startReq.patch(metadata.toString().toRequestBody(JSON_MEDIA))
        }
        val sessionUrl = execute(startReq).use { res ->
            if (!res.isSuccessful) return false
            res.header("Location") ?: return false
        }
        val countingBody = CountingRequestBody(local, mime, progress)
        execute(Request.Builder().url(sessionUrl).put(countingBody)).use { res ->
            if (!res.isSuccessful) return false
            val json = JSONObject(res.body?.string() ?: "{}")
            val id = json.optString("id")
            if (id.isNotEmpty()) {
                idCache[clean] = id
                mimeCache[id] = mime
            }
            return true
        }
    }

    override fun mkdir(path: String): Boolean {
        val clean = path.trim('/')
        val parentId = resolveId(parentRemote(clean)) ?: return false
        val name = clean.substringAfterLast('/')
        val metadata = JSONObject().apply {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            put("parents", JSONArray().put(parentId))
        }
        val req = Request.Builder().url("https://www.googleapis.com/drive/v3/files")
            .post(metadata.toString().toRequestBody(JSON_MEDIA))
        execute(req).use { res ->
            if (!res.isSuccessful) return false
            val id = JSONObject(res.body?.string() ?: "{}").optString("id")
            if (id.isNotEmpty()) {
                idCache[clean] = id
                mimeCache[id] = FOLDER_MIME
            }
            return true
        }
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        val id = resolveId(path) ?: return false
        // 完全削除ではなくゴミ箱へ移す（Narra Filesの安全設計に合わせる）
        val body = JSONObject().put("trashed", true).toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder().url("https://www.googleapis.com/drive/v3/files/$id").patch(body)
        execute(req).use { res ->
            if (res.isSuccessful) {
                val clean = path.trim('/')
                idCache.keys.removeAll { it == clean || it.startsWith("$clean/") }
            }
            return res.isSuccessful
        }
    }

    override fun rename(from: String, to: String): Boolean {
        val id = resolveId(from) ?: return false
        val fromParent = parentRemote(from.trim('/'))
        val toClean = to.trim('/')
        val toParent = parentRemote(toClean)
        val newName = toClean.substringAfterLast('/')
        val builder = "https://www.googleapis.com/drive/v3/files/$id".toHttpUrl().newBuilder()
        if (fromParent != toParent) {
            val newParentId = resolveId(toParent) ?: return false
            val oldParentId = resolveId(fromParent) ?: return false
            builder.addQueryParameter("addParents", newParentId)
            builder.addQueryParameter("removeParents", oldParentId)
        }
        val body = JSONObject().put("name", newName).toString().toRequestBody(JSON_MEDIA)
        execute(Request.Builder().url(builder.build()).patch(body)).use { res ->
            if (res.isSuccessful) {
                val fromClean = from.trim('/')
                idCache.keys.removeAll { it == fromClean || it.startsWith("$fromClean/") }
                idCache[toClean] = id
            }
            return res.isSuccessful
        }
    }

    override fun close() { }

    private class CountingRequestBody(
        private val file: File,
        private val mime: String,
        private val progress: (Long, Long) -> Unit
    ) : RequestBody() {
        override fun contentType() = mime.toMediaType()
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length()
            val counting = object : ForwardingSink(sink) {
                var written = 0L
                override fun write(source: Buffer, byteCount: Long) {
                    super.write(source, byteCount)
                    written += byteCount
                    progress(written, total)
                }
            }.buffer()
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    counting.write(buf, 0, n)
                }
            }
            counting.flush()
        }
    }

    companion object {
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()

        // Driveの検索クエリ文字列リテラル用エスケープ
        fun escapeQueryValue(value: String): String =
            value.replace("\\", "\\\\").replace("'", "\\'")

        // 拡張子からMIMEタイプを判定する（判定できない場合は octet-stream）
        fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext.isEmpty()) return "application/octet-stream"
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: when (ext) {
                    "mkv" -> "video/x-matroska"
                    "md" -> "text/markdown"
                    else -> "application/octet-stream"
                }
        }
    }
}

package com.narra.files

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder

// OneDrive連携（v0.17.0で追加予定、未pushの準備版）
// Microsoft Graph v1.0（/me/drive）。削除はごみ箱へ移る（復元可能）。

class OneDriveRemoteClient(connId: Long) : RemoteClient {
    private val tokens = CloudTokenProvider(CloudSession.requireContext(), "onedrive", connId) { OneDriveAuth.refresh(it) }
    private val http = CloudHttp.client

    private fun execute(builder: Request.Builder, withAuth: Boolean = true): okhttp3.Response {
        if (!withAuth) return http.newCall(builder.build()).execute()
        val res = http.newCall(builder.header("Authorization", "Bearer ${tokens.accessToken()}").build()).execute()
        if (res.code == 401) {
            res.close()
            return http.newCall(builder.header("Authorization", "Bearer ${tokens.refreshNow()}").build()).execute()
        }
        return res
    }

    // パス部分をセグメントごとにURLエンコードする（区切りの/は残す）
    private fun encodePath(path: String): String =
        path.trim('/').split('/').filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun itemUrl(path: String): String {
        val clean = path.trim('/')
        return if (clean.isEmpty()) "$BASE/root" else "$BASE/root:/${encodePath(clean)}:"
    }

    private fun childrenUrl(path: String): String {
        val clean = path.trim('/')
        return if (clean.isEmpty()) "$BASE/root/children" else "$BASE/root:/${encodePath(clean)}:/children"
    }

    override fun list(path: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var url: String? = childrenUrl(path) + "?\$top=200&\$select=name,size,folder"
        while (url != null) {
            val current = url
            execute(Request.Builder().url(current).get()).use { res ->
                if (!res.isSuccessful) throw IllegalStateException("OneDriveの一覧取得に失敗しました (${res.code})")
                val json = JSONObject(res.body?.string() ?: "{}")
                val value = json.optJSONArray("value")
                if (value != null) {
                    for (i in 0 until value.length()) {
                        val item = value.getJSONObject(i)
                        val name = item.optString("name")
                        out.add(
                            RemoteEntry(
                                name = name,
                                isDir = item.has("folder"),
                                size = item.optLong("size", 0L),
                                path = joinRemote(path, name)
                            )
                        )
                    }
                }
                url = json.optString("@odata.nextLink").ifEmpty { null }
            }
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        execute(Request.Builder().url(itemUrl(path) + "/content").get()).use { res ->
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
        return if (local.length() <= SIMPLE_LIMIT) {
            uploadSimple(local, remotePath, progress)
        } else {
            uploadSession(local, remotePath, progress)
        }
    }

    private fun uploadSimple(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        val body = local.readBytes().toRequestBody(OCTET_MEDIA)
        execute(Request.Builder().url(itemUrl(remotePath) + "/content").put(body)).use { res ->
            if (res.isSuccessful) progress(local.length(), local.length())
            return res.isSuccessful
        }
    }

    private fun uploadSession(local: File, remotePath: String, progress: (Long, Long) -> Unit): Boolean {
        val total = local.length()
        val sessionBody = JSONObject().put(
            "item", JSONObject().put("@microsoft.graph.conflictBehavior", "replace")
        )
        val uploadUrl = execute(
            Request.Builder()
                .url(itemUrl(remotePath) + "/createUploadSession")
                .post(sessionBody.toString().toRequestBody(JSON_MEDIA))
        ).use { res ->
            if (!res.isSuccessful) return false
            JSONObject(res.body?.string() ?: "{}").optString("uploadUrl")
        }
        if (uploadUrl.isEmpty()) return false

        var offset = 0L
        RandomAccessFile(local, "r").use { raf ->
            val buf = ByteArray(CHUNK_BYTES)
            while (offset < total) {
                val want = minOf(CHUNK_BYTES.toLong(), total - offset).toInt()
                raf.seek(offset)
                raf.readFully(buf, 0, want)
                val end = offset + want - 1
                // アップロード用URLは事前認可済みのため、Authorizationヘッダを付けない
                val ok = execute(
                    Request.Builder()
                        .url(uploadUrl)
                        .header("Content-Range", "bytes $offset-$end/$total")
                        .put(buf.copyOf(want).toRequestBody(OCTET_MEDIA)),
                    withAuth = false
                ).use { it.isSuccessful }
                if (!ok) return false
                offset += want
                progress(offset, total)
            }
        }
        return true
    }

    override fun mkdir(path: String): Boolean {
        val clean = path.trim('/')
        val parent = parentRemote(clean)
        val name = clean.substringAfterLast('/')
        val body = JSONObject()
            .put("name", name)
            .put("folder", JSONObject())
            .put("@microsoft.graph.conflictBehavior", "fail")
        execute(
            Request.Builder().url(childrenUrl(parent))
                .post(body.toString().toRequestBody(JSON_MEDIA))
        ).use { return it.isSuccessful }
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        execute(Request.Builder().url(itemUrl(path)).delete()).use { return it.isSuccessful }
    }

    override fun rename(from: String, to: String): Boolean {
        val fromClean = from.trim('/')
        val toClean = to.trim('/')
        val fromParent = parentRemote(fromClean)
        val toParent = parentRemote(toClean)
        val body = JSONObject().put("name", toClean.substringAfterLast('/'))
        if (fromParent != toParent) {
            val parentPath = if (toParent.isEmpty()) "/drive/root:" else "/drive/root:/${encodePath(toParent)}"
            body.put("parentReference", JSONObject().put("path", parentPath))
        }
        execute(
            Request.Builder().url(itemUrl(fromClean))
                .patch(body.toString().toRequestBody(JSON_MEDIA))
        ).use { return it.isSuccessful }
    }

    override fun close() { }

    companion object {
        private const val BASE = "https://graph.microsoft.com/v1.0/me/drive"
        private val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()
        private const val SIMPLE_LIMIT = 4L * 1024 * 1024
        // 320KiBの倍数である必要がある（10MiB = 327680 * 32）
        private const val CHUNK_BYTES = 10 * 1024 * 1024
    }
}

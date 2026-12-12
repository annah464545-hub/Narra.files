package com.narra.files

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

// Dropbox連携（v0.17.0で追加予定、未pushの準備版）
// API v2。削除はdelete_v2（Dropbox側の「削除済みファイル」へ移る＝復元可能）。

class DropboxRemoteClient(connId: Long) : RemoteClient {
    private val tokens = CloudTokenProvider(CloudSession.requireContext(), "dropbox", connId) { DropboxAuth.refresh(it) }
    private val http = CloudHttp.client

    private fun execute(builder: Request.Builder): okhttp3.Response {
        val res = http.newCall(builder.header("Authorization", "Bearer ${tokens.accessToken()}").build()).execute()
        if (res.code == 401) {
            res.close()
            return http.newCall(builder.header("Authorization", "Bearer ${tokens.refreshNow()}").build()).execute()
        }
        return res
    }

    private fun rpc(endpoint: String, arg: JSONObject): JSONObject {
        val req = Request.Builder()
            .url("https://api.dropboxapi.com/2/$endpoint")
            .post(arg.toString().toRequestBody(JSON_MEDIA))
        execute(req).use { res ->
            val text = res.body?.string() ?: "{}"
            if (!res.isSuccessful) throw IllegalStateException("Dropboxの操作に失敗しました (${res.code})")
            return JSONObject(text)
        }
    }

    // Dropboxのパスは先頭スラッシュ付き。ルートだけ空文字。
    private fun dbxPath(path: String): String {
        val clean = path.trim('/')
        return if (clean.isEmpty()) "" else "/$clean"
    }

    override fun list(path: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var result = rpc(
            "files/list_folder",
            JSONObject().put("path", dbxPath(path)).put("recursive", false)
        )
        while (true) {
            val entries = result.optJSONArray("entries")
            if (entries != null) {
                for (i in 0 until entries.length()) {
                    val e = entries.getJSONObject(i)
                    val name = e.optString("name")
                    val display = e.optString("path_display", "/$name").trim('/')
                    out.add(
                        RemoteEntry(
                            name = name,
                            isDir = e.optString(".tag") == "folder",
                            size = e.optLong("size", 0L),
                            path = display
                        )
                    )
                }
            }
            if (!result.optBoolean("has_more", false)) break
            result = rpc(
                "files/list_folder/continue",
                JSONObject().put("cursor", result.getString("cursor"))
            )
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun download(path: String, dest: File, total: Long, progress: (Long, Long) -> Unit): Boolean {
        val arg = JSONObject().put("path", dbxPath(path))
        val req = Request.Builder()
            .url("https://content.dropboxapi.com/2/files/download")
            .header("Dropbox-API-Arg", asciiJson(arg))
            .post(ByteArray(0).toRequestBody(null))
        execute(req).use { res ->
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
        val target = dbxPath(remotePath)
        return if (local.length() <= SESSION_THRESHOLD) {
            uploadSingle(local, target, progress)
        } else {
            uploadSession(local, target, progress)
        }
    }

    private fun uploadSingle(local: File, target: String, progress: (Long, Long) -> Unit): Boolean {
        val arg = JSONObject()
            .put("path", target)
            .put("mode", "overwrite")
            .put("autorename", false)
        val body = local.readBytes().toRequestBody(OCTET_MEDIA)
        val req = Request.Builder()
            .url("https://content.dropboxapi.com/2/files/upload")
            .header("Dropbox-API-Arg", asciiJson(arg))
            .post(body)
        execute(req).use { res ->
            if (res.isSuccessful) progress(local.length(), local.length())
            return res.isSuccessful
        }
    }

    private fun uploadSession(local: File, target: String, progress: (Long, Long) -> Unit): Boolean {
        val total = local.length()
        val startArg = JSONObject().put("close", false)
        val sessionId = execute(
            Request.Builder()
                .url("https://content.dropboxapi.com/2/files/upload_session/start")
                .header("Dropbox-API-Arg", asciiJson(startArg))
                .post(ByteArray(0).toRequestBody(null))
        ).use { res ->
            if (!res.isSuccessful) return false
            JSONObject(res.body?.string() ?: "{}").optString("session_id")
        }
        if (sessionId.isEmpty()) return false

        var offset = 0L
        RandomAccessFile(local, "r").use { raf ->
            val buf = ByteArray(CHUNK_BYTES)
            while (offset < total) {
                val want = minOf(CHUNK_BYTES.toLong(), total - offset).toInt()
                raf.seek(offset)
                raf.readFully(buf, 0, want)
                val isLast = offset + want >= total
                if (!isLast) {
                    val arg = JSONObject()
                        .put("cursor", JSONObject().put("session_id", sessionId).put("offset", offset))
                        .put("close", false)
                    val ok = execute(
                        Request.Builder()
                            .url("https://content.dropboxapi.com/2/files/upload_session/append_v2")
                            .header("Dropbox-API-Arg", asciiJson(arg))
                            .post(buf.copyOf(want).toRequestBody(OCTET_MEDIA))
                    ).use { it.isSuccessful }
                    if (!ok) return false
                    offset += want
                    progress(offset, total)
                } else {
                    val arg = JSONObject()
                        .put("cursor", JSONObject().put("session_id", sessionId).put("offset", offset))
                        .put(
                            "commit", JSONObject()
                                .put("path", target)
                                .put("mode", "overwrite")
                                .put("autorename", false)
                        )
                    val ok = execute(
                        Request.Builder()
                            .url("https://content.dropboxapi.com/2/files/upload_session/finish")
                            .header("Dropbox-API-Arg", asciiJson(arg))
                            .post(buf.copyOf(want).toRequestBody(OCTET_MEDIA))
                    ).use { it.isSuccessful }
                    if (!ok) return false
                    offset += want
                    progress(offset, total)
                }
            }
        }
        return true
    }

    override fun mkdir(path: String): Boolean {
        return try {
            rpc(
                "files/create_folder_v2",
                JSONObject().put("path", dbxPath(path)).put("autorename", false)
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun delete(path: String, isDir: Boolean): Boolean {
        return try {
            rpc("files/delete_v2", JSONObject().put("path", dbxPath(path)))
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun rename(from: String, to: String): Boolean {
        return try {
            rpc(
                "files/move_v2",
                JSONObject()
                    .put("from_path", dbxPath(from))
                    .put("to_path", dbxPath(to))
                    .put("autorename", false)
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun close() { }

    companion object {
        private val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()
        private const val SESSION_THRESHOLD = 32L * 1024 * 1024
        private const val CHUNK_BYTES = 8 * 1024 * 1024

        // Dropbox-API-ArgヘッダはASCIIのみ許容のため、非ASCIIを\uXXXXへ逃がす
        fun asciiJson(json: JSONObject): String {
            val raw = json.toString()
            val sb = StringBuilder(raw.length + 16)
            for (ch in raw) {
                if (ch.code in 32..126) sb.append(ch) else sb.append(String.format("\\u%04x", ch.code))
            }
            return sb.toString()
        }
    }
}

package com.narra.files

import android.content.Context
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

// Dropbox / OneDrive 共通のOAuth（PKCE）まわり（v0.17.0で追加予定、未pushの準備版）
// どちらも公開クライアント（シークレットなし）＋PKCE方式。
// 認可はブラウザで開き、narrafiles://oauth/<provider> へ戻ってくるコードを交換する。
// リフレッシュトークンは端末内のアプリ専用領域にのみ保存する（外部送信なし）。

// MainActivity側でapplicationContextを入れておく（DriveSessionと同じ方式）
object CloudSession {
    @Volatile var appContext: Context? = null

    fun requireContext(): Context =
        appContext ?: throw IllegalStateException("アプリの初期化が完了していません")
}

object Pkce {
    private val random = SecureRandom()

    fun newVerifier(): String {
        val bytes = ByteArray(48)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun newState(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

data class CloudTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs - 60_000
}

object CloudTokenStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("narra_cloud_tokens", Context.MODE_PRIVATE)

    private fun key(provider: String, connId: Long, field: String) = "$provider.$connId.$field"

    fun save(ctx: Context, provider: String, connId: Long, tokens: CloudTokens) {
        sp(ctx).edit()
            .putString(key(provider, connId, "access"), tokens.accessToken)
            .putString(key(provider, connId, "refresh"), tokens.refreshToken)
            .putLong(key(provider, connId, "expires"), tokens.expiresAtMs)
            .apply()
    }

    fun load(ctx: Context, provider: String, connId: Long): CloudTokens? {
        val p = sp(ctx)
        val access = p.getString(key(provider, connId, "access"), null) ?: return null
        val refresh = p.getString(key(provider, connId, "refresh"), null) ?: return null
        val expires = p.getLong(key(provider, connId, "expires"), 0L)
        return CloudTokens(access, refresh, expires)
    }

    fun clear(ctx: Context, provider: String, connId: Long) {
        sp(ctx).edit()
            .remove(key(provider, connId, "access"))
            .remove(key(provider, connId, "refresh"))
            .remove(key(provider, connId, "expires"))
            .apply()
    }

    // 認可の途中状態（ブラウザから戻ってきたコードと照合する）
    fun savePending(ctx: Context, provider: String, connId: Long, state: String, verifier: String) {
        sp(ctx).edit()
            .putString("pending.provider", provider)
            .putLong("pending.connId", connId)
            .putString("pending.state", state)
            .putString("pending.verifier", verifier)
            .apply()
    }

    data class Pending(val provider: String, val connId: Long, val state: String, val verifier: String)

    fun loadPending(ctx: Context): Pending? {
        val p = sp(ctx)
        val provider = p.getString("pending.provider", null) ?: return null
        val state = p.getString("pending.state", null) ?: return null
        val verifier = p.getString("pending.verifier", null) ?: return null
        return Pending(provider, p.getLong("pending.connId", 0L), state, verifier)
    }

    fun clearPending(ctx: Context) {
        sp(ctx).edit()
            .remove("pending.provider")
            .remove("pending.connId")
            .remove("pending.state")
            .remove("pending.verifier")
            .apply()
    }
}

object CloudHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    fun postForm(url: String, fields: Map<String, String>): JSONObject {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(url).post(body).build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string() ?: "{}"
            if (!res.isSuccessful) {
                throw IllegalStateException("認可サーバーがエラーを返しました (${res.code})")
            }
            return JSONObject(text)
        }
    }

    fun tokensFrom(json: JSONObject, fallbackRefresh: String = ""): CloudTokens {
        val access = json.getString("access_token")
        val refresh = json.optString("refresh_token").ifEmpty { fallbackRefresh }
        val expiresIn = json.optLong("expires_in", 3600L)
        return CloudTokens(access, refresh, System.currentTimeMillis() + expiresIn * 1000)
    }
}

object DropboxAuth {
    // Dropbox App Consoleで発行されるApp key（公開情報。シークレットは使わない）
    const val APP_KEY = "1320j3uwgpyard6"
    const val REDIRECT_URI = "narrafiles://oauth/dropbox"
    const val SCOPES = "account_info.read files.metadata.read files.metadata.write files.content.read files.content.write"

    fun authorizeUrl(state: String, verifier: String): String =
        "https://www.dropbox.com/oauth2/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", APP_KEY)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT_URI)
            .addQueryParameter("token_access_type", "offline")
            .addQueryParameter("scope", SCOPES)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", Pkce.challenge(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .build().toString()

    fun exchangeCode(code: String, verifier: String): CloudTokens {
        val json = CloudHttp.postForm(
            "https://api.dropboxapi.com/oauth2/token",
            mapOf(
                "code" to code,
                "grant_type" to "authorization_code",
                "client_id" to APP_KEY,
                "redirect_uri" to REDIRECT_URI,
                "code_verifier" to verifier
            )
        )
        return CloudHttp.tokensFrom(json)
    }

    fun refresh(refreshToken: String): CloudTokens {
        val json = CloudHttp.postForm(
            "https://api.dropboxapi.com/oauth2/token",
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to APP_KEY,
                "refresh_token" to refreshToken
            )
        )
        return CloudHttp.tokensFrom(json, refreshToken)
    }
}

object OneDriveAuth {
    // Microsoft Entraのアプリ登録で発行されるApplication (client) ID（公開情報）
    const val CLIENT_ID = "59ca8864-a1ec-46af-935f-3ede38fa3cbe"
    const val REDIRECT_URI = "narrafiles://oauth/onedrive"
    const val SCOPES = "offline_access User.Read Files.ReadWrite"
    private const val AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0"

    fun authorizeUrl(state: String, verifier: String): String =
        "$AUTHORITY/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", CLIENT_ID)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT_URI)
            .addQueryParameter("response_mode", "query")
            .addQueryParameter("scope", SCOPES)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", Pkce.challenge(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .build().toString()

    fun exchangeCode(code: String, verifier: String): CloudTokens {
        val json = CloudHttp.postForm(
            "$AUTHORITY/token",
            mapOf(
                "code" to code,
                "grant_type" to "authorization_code",
                "client_id" to CLIENT_ID,
                "redirect_uri" to REDIRECT_URI,
                "code_verifier" to verifier,
                "scope" to SCOPES
            )
        )
        return CloudHttp.tokensFrom(json)
    }

    fun refresh(refreshToken: String): CloudTokens {
        val json = CloudHttp.postForm(
            "$AUTHORITY/token",
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to CLIENT_ID,
                "refresh_token" to refreshToken,
                "scope" to SCOPES
            )
        )
        return CloudHttp.tokensFrom(json, refreshToken)
    }
}

// トークンの取得・自動更新をまとめる（RemoteClient側から使う）
class CloudTokenProvider(
    private val ctx: Context,
    private val provider: String,
    private val connId: Long,
    private val refresher: (String) -> CloudTokens
) {
    @Volatile private var cached: CloudTokens? = CloudTokenStore.load(ctx, provider, connId)

    fun accessToken(): String {
        val current = cached ?: throw IllegalStateException("認可が必要です。接続を選び直してください")
        if (!current.isExpired()) return current.accessToken
        return refreshNow()
    }

    fun refreshNow(): String {
        val current = cached ?: throw IllegalStateException("認可が必要です。接続を選び直してください")
        val fresh = refresher(current.refreshToken)
        cached = fresh
        CloudTokenStore.save(ctx, provider, connId, fresh)
        return fresh.accessToken
    }
}

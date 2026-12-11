package com.weiai.suiji

import android.content.Context
import android.net.Uri
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 自实现 OAuth2 授权码 + PKCE。
 *
 * 为什么不用 MSAL：MSAL 8.7.1 的 common 依赖 com.microsoft.device.display:display-mask:0.3.0，
 * 该坐标在 Maven Central / Google Maven 都不存在（打包事故），排除它又有运行时缺类的风险。
 * 我们只有一个客户端、一种平台，自己走标准 PKCE 反而更可控、依赖更少。
 *
 * 约定：
 * - scopes 必须包含 offline_access 才能拿 refresh_token。
 * - token 端点对个人账户走 /common，与应用注册的「任何 Entra ID 租户 + 个人账户」一致。
 */
class OAuthManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun isSignedIn(): Boolean = !prefs.getString(KEY_REFRESH, null).isNullOrBlank()

    fun email(): String = prefs.getString(KEY_EMAIL, "").orEmpty()

    fun saveEmail(value: String) {
        prefs.edit().putString(KEY_EMAIL, value).apply()
    }

    fun fail(message: String) {
        prefs.edit().putString(KEY_ERROR, message).apply()
    }

    fun consumeError(): String? {
        val value = prefs.getString(KEY_ERROR, null) ?: return null
        prefs.edit().remove(KEY_ERROR).apply()
        return value
    }

    fun logout() {
        prefs.edit().clear().apply()
    }

    /** 生成授权 URL，并把 code_verifier / state 落到本地，回调时校验。 */
    fun begin(): Uri {
        val verifier = randomToken(64)
        val state = randomToken(16)
        prefs.edit().putString(KEY_VERIFIER, verifier).putString(KEY_STATE, state).apply()

        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

        return Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_mode", "query")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("prompt", "select_account")
            .build()
    }

    /** 用授权码换 token；成功返回 null，失败返回可读错误。阻塞调用，必须在子线程。 */
    fun exchange(code: String, state: String?): String? {
        val expected = prefs.getString(KEY_STATE, "").orEmpty()
        // 严格校验：回调里没有 state、或 state 对不上，一律中止。
        // 上一版是 `!state.isNullOrBlank() && ...`，等于把参数删掉就能绕过 CSRF 校验。
        if (expected.isBlank() || state.isNullOrBlank() || state != expected) {
            return "state 校验失败，已中止（可能是过期的登录页）"
        }
        // 先把 verifier 取出来再用：下面要清掉一次性凭据，
        // 之前是先 remove 再 getString，等于每次都发空 code_verifier，微软必回 AADSTS70000。
        val verifier = prefs.getString(KEY_VERIFIER, "").orEmpty()
        prefs.edit().remove(KEY_STATE).remove(KEY_VERIFIER).apply()
        if (verifier.isBlank()) return "登录凭据已失效，请重新点「用 Microsoft 账户登录」"

        val form = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", verifier)
            .add("scope", SCOPE)
            .build()
        val request = Request.Builder().url(TOKEN_ENDPOINT).post(form).build()

        return runCatching {
            http.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    parseError(body)
                } else {
                    saveTokens(JSONObject(body))
                    null
                }
            }
        }.getOrElse { it.message ?: "网络异常" }
    }

    /** 取 access token：内存/持久缓存有效就直接用，否则 refresh。阻塞调用，必须在子线程。 */
    @Synchronized
    fun accessToken(): String {
        val cached = prefs.getString(KEY_ACCESS, null)
        val expiresAt = prefs.getLong(KEY_EXPIRES, 0L)
        if (!cached.isNullOrBlank() && System.currentTimeMillis() < expiresAt - 60_000L) return cached

        val refresh = prefs.getString(KEY_REFRESH, null)
        if (refresh.isNullOrBlank()) throw AuthExpiredException("还没有登录")

        val form = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("scope", SCOPE)
            .build()
        val request = Request.Builder().url(TOKEN_ENDPOINT).post(form).build()

        http.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (body.contains("invalid_grant") || body.contains("invalid_request")) {
                    prefs.edit().remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES).apply()
                    throw AuthExpiredException("登录已失效（invalid_grant），请重新登录")
                }
                throw AuthExpiredException("刷新 token 失败：${parseError(body)}")
            }
            saveTokens(JSONObject(body))
            return prefs.getString(KEY_ACCESS, "").orEmpty()
        }
    }

    /** 401 时用：丢掉缓存的 access token，强制走一次 refresh。失败抛 AuthExpiredException。 */
    @Synchronized
    fun forceRefresh(): String {
        prefs.edit().remove(KEY_ACCESS).remove(KEY_EXPIRES).apply()
        return accessToken()
    }

    private fun saveTokens(payload: JSONObject) {
        val expiresAt = System.currentTimeMillis() + payload.optLong("expires_in", 3600L) * 1000L
        val editor = prefs.edit()
            .putString(KEY_ACCESS, payload.optString("access_token"))
            .putLong(KEY_EXPIRES, expiresAt)
        val newRefresh = payload.optString("refresh_token")
        if (newRefresh.isNotBlank()) editor.putString(KEY_REFRESH, newRefresh)
        editor.apply()
    }

    private fun parseError(body: String): String = runCatching {
        val o = JSONObject(body)
        listOf(o.optString("error"), o.optString("error_description"))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }.getOrElse { body.take(300) }

    private fun randomToken(length: Int): String {
        val bytes = ByteArray(length)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).take(length)
    }

    companion object {
        private const val PREF = "suiji_oauth"
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRES = "expires_at"
        private const val KEY_EMAIL = "email"
        private const val KEY_ERROR = "last_error"
        private const val KEY_VERIFIER = "code_verifier"
        private const val KEY_STATE = "state"

        const val CLIENT_ID = "b7bb155d-f2fb-4272-a3c7-5780f646700c"
        const val REDIRECT_URI = "msauth://com.weiai.suiji/Gcx2uK1UIqy2ORfp9esENK0QQ9k%3D"

        private const val SCOPE = "Files.ReadWrite offline_access"
        private const val AUTH_ENDPOINT = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        private const val TOKEN_ENDPOINT = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
    }
}

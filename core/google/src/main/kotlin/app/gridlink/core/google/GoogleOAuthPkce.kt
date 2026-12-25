package app.gridlink.core.google

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Tokens returned by Google's OAuth 2.0 token endpoint (RFC 6749 §5.1).
 *
 * Sensitive fields are masked in [toString] so tokens are never accidentally printed to logs.
 */
@Serializable
data class GoogleOAuthTokens(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long = 3600,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("id_token") val idToken: String? = null,
    @SerialName("scope") val scope: String? = null,
) {
    override fun toString(): String =
        "GoogleOAuthTokens(accessToken=***, refreshToken=${if (refreshToken.isNullOrEmpty()) "null" else "***"}, " +
            "expiresIn=$expiresIn, tokenType=$tokenType, idToken=${if (idToken.isNullOrEmpty()) "null" else "***"}, " +
            "scope=$scope)"
}

/**
 * One in-flight OAuth 2.0 Authorization Code + PKCE (RFC 7636) session.
 *
 * [codeVerifier] and [state] are ephemeral secrets for the duration of the sign-in flow and
 * are masked in [toString].
 */
data class PkceSession(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val redirectUri: String,
    val clientId: String,
    val scope: String,
) {
    override fun toString(): String =
        "PkceSession(codeVerifier=***, codeChallenge=$codeChallenge, state=***, " +
            "redirectUri=$redirectUri, clientId=$clientId, scope=$scope)"
}

/** Outcome of validating an OAuth redirect callback against a [PkceSession]. */
sealed interface GoogleCallbackResult {
    data class Authorized(val code: String) : GoogleCallbackResult

    data class Denied(val error: String, val description: String = "") : GoogleCallbackResult

    data class Invalid(val reason: String) : GoogleCallbackResult
}

/** Exception thrown when a Google OAuth token/revocation request fails. */
class GoogleOAuthException(
    message: String,
    val httpCode: Int? = null,
    val oauthError: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Pure-JVM OAuth 2.0 Authorization Code + PKCE (S256) client for Google accounts.
 *
 * Google does not permit Gmail/Calendar/Tasks/Contacts scopes on the Device Authorization Grant
 * (RFC 8628), so native Android sign-in uses a public client with PKCE and a custom redirect URI
 * derived from the Google Cloud Android OAuth client ID (no `client_secret`).
 *
 * Stage 1 intentionally defaults to [IDENTITY_SCOPES] only; service scopes are added explicitly
 * when each integration stage is approved.
 */
class GoogleOAuthPkce internal constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val authorizationEndpoint: String,
    private val tokenEndpoint: String,
    private val revokeEndpoint: String,
    private val secureRandom: SecureRandom,
) {
    constructor() : this(
        httpClient = defaultHttpClient(),
        json = DefaultJson,
        authorizationEndpoint = DEFAULT_AUTHORIZATION_ENDPOINT,
        tokenEndpoint = DEFAULT_TOKEN_ENDPOINT,
        revokeEndpoint = DEFAULT_REVOKE_ENDPOINT,
        secureRandom = SecureRandom(),
    )

    /** Create a fresh PKCE session with a cryptographically random verifier and anti-CSRF state. */
    fun createSession(
        clientId: String,
        redirectUri: String,
        scope: String = IDENTITY_SCOPES,
    ): PkceSession {
        require(clientId.isNotBlank()) { "Google OAuth clientId must not be blank" }
        require(redirectUri.isNotBlank()) { "Google OAuth redirectUri must not be blank" }
        require(scope.isNotBlank()) { "Google OAuth scope must not be blank" }

        val verifier = generateCodeVerifier(secureRandom)
        val challenge = computeCodeChallenge(verifier)
        val state = generateRandomToken(secureRandom, STATE_RANDOM_BYTES)
        return PkceSession(
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = state,
            redirectUri = redirectUri,
            clientId = clientId,
            scope = scope,
        )
    }

    /** Build the Google authorization URL to open in a browser or Custom Tab. */
    fun authorizationUrl(
        session: PkceSession,
        loginHint: String? = null,
    ): String = authorizationEndpoint.toHttpUrl().newBuilder()
        .addQueryParameter("client_id", session.clientId)
        .addQueryParameter("redirect_uri", session.redirectUri)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("scope", session.scope)
        .addQueryParameter("code_challenge", session.codeChallenge)
        .addQueryParameter("code_challenge_method", CHALLENGE_METHOD_S256)
        .addQueryParameter("state", session.state)
        .addQueryParameter("access_type", "offline")
        .addQueryParameter("prompt", "consent")
        .apply {
            if (!loginHint.isNullOrBlank()) {
                addQueryParameter("login_hint", loginHint.trim())
            }
        }
        .build()
        .toString()

    /**
     * Validate a full callback URI (e.g. `com.googleusercontent.apps.<id>:/oauth2redirect?code=...`)
     * against [session]. Uses [URI] so custom Android schemes work cleanly on the JVM.
     */
    fun validateCallbackUri(session: PkceSession, callbackUri: String): GoogleCallbackResult {
        val uri = runCatching { URI(callbackUri) }.getOrNull()
            ?: return GoogleCallbackResult.Invalid("Malformed callback URI")
        val params = parseQueryParams(uri.rawQuery)
        return validateCallback(
            session = session,
            code = params["code"],
            state = params["state"],
            error = params["error"],
            errorDescription = params["error_description"],
        )
    }

    /** Validate parsed callback query parameters against [session] using constant-time state comparison. */
    fun validateCallback(
        session: PkceSession,
        code: String?,
        state: String?,
        error: String?,
        errorDescription: String? = null,
    ): GoogleCallbackResult {
        if (state.isNullOrEmpty() || !constantTimeEquals(state, session.state)) {
            return GoogleCallbackResult.Invalid("OAuth state mismatch")
        }
        if (!error.isNullOrBlank()) {
            return GoogleCallbackResult.Denied(error = error, description = errorDescription.orEmpty())
        }
        if (code.isNullOrBlank()) {
            return GoogleCallbackResult.Invalid("Missing authorization code")
        }
        return GoogleCallbackResult.Authorized(code)
    }

    /** Exchange an authorization code and its PKCE verifier for OAuth tokens. */
    suspend fun exchangeCode(
        session: PkceSession,
        authorizationCode: String,
    ): GoogleOAuthTokens = withContext(Dispatchers.IO) {
        require(authorizationCode.isNotBlank()) { "Authorization code must not be blank" }
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", authorizationCode)
            .add("client_id", session.clientId)
            .add("redirect_uri", session.redirectUri)
            .add("code_verifier", session.codeVerifier)
            .build()
        postTokenRequest(form, operation = "Token exchange")
    }

    /** Exchange a refresh token for a fresh access token (public client, no secret). */
    suspend fun refresh(
        refreshToken: String,
        clientId: String,
    ): GoogleOAuthTokens = withContext(Dispatchers.IO) {
        require(refreshToken.isNotBlank()) { "Refresh token must not be blank" }
        require(clientId.isNotBlank()) { "Google OAuth clientId must not be blank" }
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId)
            .build()
        postTokenRequest(form, operation = "Token refresh")
    }

    /**
     * Revoke an access or refresh token on sign-out.
     * Returns `true` when revoked (2xx), `false` when Google reports the token is already invalid (400).
     */
    suspend fun revoke(token: String): Boolean = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext false
        val form = FormBody.Builder()
            .add("token", token)
            .build()
        val request = Request.Builder()
            .url(revokeEndpoint)
            .post(form)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> true
                response.code == HTTP_BAD_REQUEST -> false
                else -> throw GoogleOAuthException(
                    message = "Token revocation failed: HTTP ${response.code}",
                    httpCode = response.code,
                )
            }
        }
    }

    private fun postTokenRequest(form: FormBody, operation: String): GoogleOAuthTokens {
        val request = Request.Builder()
            .url(tokenEndpoint)
            .post(form)
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val (oauthError, oauthDescription) = parseOAuthError(body)
                val detail = listOfNotNull(
                    oauthError?.takeIf { it.isNotBlank() },
                    oauthDescription.takeIf { it.isNotBlank() },
                ).joinToString(": ")
                val message = if (detail.isNotEmpty()) {
                    "$operation failed (HTTP ${response.code}): $detail"
                } else {
                    "$operation failed: HTTP ${response.code}"
                }
                throw GoogleOAuthException(
                    message = message,
                    httpCode = response.code,
                    oauthError = oauthError,
                )
            }
            return try {
                json.decodeFromString<GoogleOAuthTokens>(body)
            } catch (e: Exception) {
                throw GoogleOAuthException(
                    message = "$operation returned invalid JSON",
                    httpCode = response.code,
                    cause = e,
                )
            }
        }
    }

    private fun parseOAuthError(body: String): Pair<String?, String> = runCatching {
        val obj = json.parseToJsonElement(body).jsonObject
        val error = obj["error"]?.jsonPrimitive?.content
        val description = obj["error_description"]?.jsonPrimitive?.content.orEmpty()
        error to description
    }.getOrDefault(null to "")

    companion object {
        const val DEFAULT_ISSUER = "https://accounts.google.com"
        const val DEFAULT_AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val DEFAULT_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val DEFAULT_REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"

        /** Minimal identity scopes only; service scopes are added in later stages. */
        const val IDENTITY_SCOPES = "openid email profile"

        private const val CHALLENGE_METHOD_S256 = "S256"
        private const val VERIFIER_RANDOM_BYTES = 32
        private const val STATE_RANDOM_BYTES = 24
        private const val GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"
        private const val HTTP_BAD_REQUEST = 400
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val IO_TIMEOUT_SECONDS = 30L

        val DefaultJson: Json = Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        /** Generate a Base64url-encoded random verifier (43 chars for 32 random bytes, RFC 7636). */
        fun generateCodeVerifier(random: SecureRandom = SecureRandom()): String =
            generateRandomToken(random, VERIFIER_RANDOM_BYTES)

        /** Compute the RFC 7636 S256 code challenge for [codeVerifier]. */
        fun computeCodeChallenge(codeVerifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
            return base64UrlNoPadding(digest)
        }

        /**
         * Build the Android reverse-DNS redirect URI required by Google OAuth for installed apps:
         * `<id>.apps.googleusercontent.com` -> `com.googleusercontent.apps.<id>:/oauth2redirect`.
         */
        fun reverseClientIdRedirectUri(
            clientId: String,
            path: String = "/oauth2redirect",
        ): String {
            val trimmed = clientId.trim()
            require(trimmed.endsWith(GOOGLE_CLIENT_ID_SUFFIX) && trimmed.length > GOOGLE_CLIENT_ID_SUFFIX.length) {
                "Invalid Google OAuth client ID format"
            }
            val normalizedPath = if (path.startsWith("/")) path else "/$path"
            val prefix = trimmed.removeSuffix(GOOGLE_CLIENT_ID_SUFFIX)
            return "com.googleusercontent.apps.$prefix:$normalizedPath"
        }

        private fun generateRandomToken(random: SecureRandom, byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            random.nextBytes(bytes)
            return base64UrlNoPadding(bytes)
        }

        private fun base64UrlNoPadding(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(
                a.toByteArray(Charsets.UTF_8),
                b.toByteArray(Charsets.UTF_8),
            )

        private fun parseQueryParams(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            return buildMap {
                for (pair in rawQuery.split('&')) {
                    if (pair.isEmpty()) continue
                    val idx = pair.indexOf('=')
                    val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
                    val rawValue = if (idx >= 0) pair.substring(idx + 1) else ""
                    val key = URLDecoder.decode(rawKey, Charsets.UTF_8.name())
                    val value = URLDecoder.decode(rawValue, Charsets.UTF_8.name())
                    putIfAbsent(key, value)
                }
            }
        }
    }
}

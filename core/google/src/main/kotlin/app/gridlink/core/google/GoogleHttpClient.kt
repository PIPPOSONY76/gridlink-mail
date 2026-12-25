package app.gridlink.core.google

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Typed failure returned by [GoogleHttpClient].
 *
 * Never contains the bearer token or raw response body.
 */
class GoogleApiException(
    message: String,
    val httpCode: Int,
    val retryAfterSeconds: Long? = null,
    val apiReason: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Minimal pure-JVM authenticated HTTP client for Google REST APIs.
 *
 * Injects `Authorization: Bearer <token>` from [tokenProvider] on every request (allowing callers
 * to plug in `OAuthTokenRefresher`), supports a configurable [baseUrl] for `MockWebServer` tests,
 * and translates HTTP error responses into [GoogleApiException] without exposing tokens.
 */
class GoogleHttpClient internal constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val baseUrl: String,
    private val tokenProvider: suspend () -> String,
) {
    constructor(
        baseUrl: String,
        tokenProvider: suspend () -> String,
        httpClient: OkHttpClient = GoogleOAuthPkce.defaultHttpClient(),
        json: Json = GoogleOAuthPkce.DefaultJson,
    ) : this(
        httpClient = httpClient,
        json = json,
        baseUrl = baseUrl,
        tokenProvider = tokenProvider,
    )

    suspend fun get(
        path: String,
        queryParams: Map<String, String> = emptyMap(),
    ): String = execute(method = "GET", path = path, queryParams = queryParams, jsonBody = null)

    suspend fun postJson(
        path: String,
        jsonBody: String,
        queryParams: Map<String, String> = emptyMap(),
    ): String = execute(method = "POST", path = path, queryParams = queryParams, jsonBody = jsonBody)

    suspend fun putJson(
        path: String,
        jsonBody: String,
        queryParams: Map<String, String> = emptyMap(),
    ): String = execute(method = "PUT", path = path, queryParams = queryParams, jsonBody = jsonBody)

    suspend fun patchJson(
        path: String,
        jsonBody: String,
        queryParams: Map<String, String> = emptyMap(),
    ): String = execute(method = "PATCH", path = path, queryParams = queryParams, jsonBody = jsonBody)

    suspend fun delete(
        path: String,
        queryParams: Map<String, String> = emptyMap(),
    ) {
        execute(method = "DELETE", path = path, queryParams = queryParams, jsonBody = null)
    }

    private suspend fun execute(
        method: String,
        path: String,
        queryParams: Map<String, String>,
        jsonBody: String?,
    ): String {
        val token = tokenProvider()
        require(token.isNotBlank()) { "Google OAuth access token must not be blank" }
        val url = buildUrl(path, queryParams)
        val body = jsonBody?.toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .method(method, body)
            .build()

        return withContext(Dispatchers.IO) {
            httpClient.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw buildApiException(
                        httpCode = response.code,
                        retryAfterHeader = response.header("Retry-After"),
                        responseBody = responseBody,
                    )
                }
                responseBody
            }
        }
    }

    private fun buildUrl(path: String, queryParams: Map<String, String>) =
        baseUrl.toHttpUrl().newBuilder()
            .apply {
                val normalized = path.trimStart('/')
                if (normalized.isNotEmpty()) {
                    addPathSegments(normalized)
                }
                for ((key, value) in queryParams) {
                    addQueryParameter(key, value)
                }
            }
            .build()

    private fun buildApiException(
        httpCode: Int,
        retryAfterHeader: String?,
        responseBody: String,
    ): GoogleApiException {
        val retryAfter = retryAfterHeader?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
        val (apiReason, apiMessage) = parseErrorEnvelope(responseBody)
        val label = when (httpCode) {
            HTTP_UNAUTHORIZED -> "Unauthorized"
            HTTP_FORBIDDEN -> "Forbidden"
            HTTP_NOT_FOUND -> "Not found"
            HTTP_GONE -> "Resource gone"
            HTTP_TOO_MANY_REQUESTS -> "Rate limited"
            in HTTP_SERVER_ERROR_START..HTTP_SERVER_ERROR_END -> "Server error"
            else -> "Request failed"
        }
        val safeDetail = listOfNotNull(
            apiReason?.takeIf { it.isNotBlank() },
            apiMessage?.takeIf { it.isNotBlank() },
        ).joinToString(": ")
        val message = if (safeDetail.isNotEmpty()) {
            "Google API $label (HTTP $httpCode): $safeDetail"
        } else {
            "Google API $label (HTTP $httpCode)"
        }
        return GoogleApiException(
            message = message,
            httpCode = httpCode,
            retryAfterSeconds = retryAfter,
            apiReason = apiReason,
        )
    }

    /**
     * Extract only safe structured fields from Google's standard JSON error envelope:
     * `{"error": {"message": "...", "status": "...", "errors": [{"reason": "..."}]}}`.
     */
    private fun parseErrorEnvelope(body: String): Pair<String?, String?> = runCatching {
        val errorObj = json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
            ?: return@runCatching null to null
        val reason = errorObj["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("reason")?.jsonPrimitive?.content
            ?: errorObj["status"]?.jsonPrimitive?.content
        val message = errorObj["message"]?.jsonPrimitive?.content
        reason to message
    }.getOrDefault(null to null)

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_GONE = 410
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVER_ERROR_START = 500
        private const val HTTP_SERVER_ERROR_END = 599
    }
}

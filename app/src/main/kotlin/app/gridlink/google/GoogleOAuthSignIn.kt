package app.gridlink.google

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import app.gridlink.BuildConfig
import app.gridlink.R
import app.gridlink.core.data.account.AccountStore
import app.gridlink.core.data.account.GoogleIdentityCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface GoogleOAuthProgress {
    data object Idle : GoogleOAuthProgress
    data object AwaitingGoogle : GoogleOAuthProgress
    data object ExchangingCode : GoogleOAuthProgress
    data object Cancelled : GoogleOAuthProgress
    data class Failed(val message: String) : GoogleOAuthProgress
}

/** App-scoped Google identity sign-in and token lifecycle. */
class GoogleOAuthSignIn(
    context: Context,
    private val accountStore: AccountStore,
    private val clientId: String,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()
    private val _progress = MutableStateFlow<GoogleOAuthProgress>(GoogleOAuthProgress.Idle)
    val progress: StateFlow<GoogleOAuthProgress> = _progress.asStateFlow()
    private val _identity = MutableStateFlow<GoogleIdentityCredentials?>(null)
    val identity: StateFlow<GoogleIdentityCredentials?> = _identity.asStateFlow()

    private val flowLock = Any()
    private var authorizationService: AuthorizationService? = null
    private var expectedState: String? = null
    @Volatile private var cancelled = false

    init {
        try {
            _identity.value = accountStore.googleIdentity()
        } catch (error: Exception) {
            _progress.value = GoogleOAuthProgress.Failed(
                appContext.getString(R.string.google_sign_in_storage_error, error.message.orEmpty()),
            )
        }
    }

    fun start(activity: Activity) {
        if (_progress.value == GoogleOAuthProgress.AwaitingGoogle ||
            _progress.value == GoogleOAuthProgress.ExchangingCode
        ) return
        if (!GoogleOAuthPolicy.isClientIdValid(clientId)) {
            _progress.value = GoogleOAuthProgress.Failed(appContext.getString(R.string.google_sign_in_configure))
            return
        }

        try {
            val serviceConfig = AuthorizationServiceConfiguration(
                Uri.parse(AUTHORIZATION_ENDPOINT),
                Uri.parse(TOKEN_ENDPOINT),
                null,
                null,
            )
            val redirectUri = redirectUri()
            // AppAuth generates unpredictable state, nonce and an S256 PKCE verifier by default.
            val request = AuthorizationRequest.Builder(
                serviceConfig,
                clientId,
                ResponseTypeValues.CODE,
                redirectUri,
            )
                .setScopes(GoogleOAuthPolicy.scopes)
                .setPromptValues("select_account", "consent")
                .setAdditionalParameters(mapOf("access_type" to "offline"))
                .build()
            val requestCode = UUID.randomUUID().hashCode()
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val completedIntent = PendingIntent.getActivity(
                activity,
                requestCode,
                Intent(activity, GoogleOAuthCallbackActivity::class.java)
                    .setAction(GoogleOAuthCallbackActivity.ACTION_COMPLETE),
                flags,
            )
            val canceledIntent = PendingIntent.getActivity(
                activity,
                requestCode + 1,
                Intent(activity, GoogleOAuthCallbackActivity::class.java)
                    .setAction(GoogleOAuthCallbackActivity.ACTION_CANCEL),
                flags,
            )

            authorizationService?.dispose()
            authorizationService = AuthorizationService(activity)
            expectedState = request.state
            synchronized(flowLock) { cancelled = false }
            _progress.value = GoogleOAuthProgress.AwaitingGoogle
            authorizationService?.performAuthorizationRequest(request, completedIntent, canceledIntent)
        } catch (error: Exception) {
            disposeAuthorizationService()
            _progress.value = GoogleOAuthProgress.Failed(
                appContext.getString(R.string.google_sign_in_error, error.message.orEmpty()),
            )
        }
    }

    fun cancel() {
        synchronized(flowLock) { cancelled = true }
        expectedState = null
        disposeAuthorizationService()
        _progress.value = GoogleOAuthProgress.Cancelled
    }

    fun onAuthorizationCancelled() {
        synchronized(flowLock) {
            if (cancelled) return
            cancelled = true
        }
        expectedState = null
        disposeAuthorizationService()
        _progress.value = GoogleOAuthProgress.Cancelled
    }

    fun onAuthorizationResult(intent: Intent) {
        if (cancelled) return
        val response = AuthorizationResponse.fromIntent(intent)
        val authorizationError = AuthorizationException.fromIntent(intent)
        if (authorizationError != null || response == null) {
            fail(
                authorizationError?.errorDescription
                    ?: authorizationError?.error
                    ?: appContext.getString(R.string.google_sign_in_unknown_error),
            )
            return
        }

        val request = response.request
        val responseScopes = request.scope?.split(' ')?.filter(String::isNotBlank)?.toSet().orEmpty()
        if (response.state.isNullOrBlank() ||
            response.state != request.state ||
            (expectedState != null && response.state != expectedState) ||
            request.clientId != clientId ||
            request.redirectUri != redirectUri() ||
            responseScopes != GoogleOAuthPolicy.scopes.toSet()
        ) {
            fail(appContext.getString(R.string.google_sign_in_invalid_response))
            return
        }
        expectedState = null
        _progress.value = GoogleOAuthProgress.ExchangingCode

        val authState = AuthState()
        authState.update(response, null)
        val service = authorizationService ?: AuthorizationService(appContext).also {
            authorizationService = it
        }
        service.performTokenRequest(response.createTokenExchangeRequest()) { tokenResponse, tokenError ->
            val accessToken = tokenResponse?.accessToken?.takeIf(String::isNotBlank)
            if (tokenError != null || accessToken == null) {
                fail(
                    tokenError?.errorDescription
                        ?: tokenError?.error
                        ?: appContext.getString(R.string.google_sign_in_token_error),
                )
                return@performTokenRequest
            }
            authState.update(tokenResponse, null)
            if (authState.refreshToken.isNullOrBlank()) {
                fail(appContext.getString(R.string.google_sign_in_refresh_missing))
                return@performTokenRequest
            }
            scope.launch {
                try {
                    val profile = loadProfile(accessToken)
                    synchronized(flowLock) {
                        if (cancelled) return@synchronized
                        val credentials = GoogleIdentityCredentials(
                            serializedAuthState = authState.jsonSerializeString(),
                            subject = profile.subject,
                            email = profile.email,
                            displayName = profile.displayName,
                        )
                        accountStore.saveGoogleIdentity(credentials)
                        _identity.value = credentials
                        _progress.value = GoogleOAuthProgress.Idle
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _progress.value = GoogleOAuthProgress.Failed(
                        appContext.getString(R.string.google_sign_in_error, error.message.orEmpty()),
                    )
                } finally {
                    disposeAuthorizationService(service)
                }
            }
        }
    }

    suspend fun freshAccessToken(): String = refreshMutex.withLock {
        val credentials = withContext(Dispatchers.IO) {
            accountStore.googleIdentity()
        } ?: throw IllegalStateException(appContext.getString(R.string.google_sign_in_required))
        val authState = AuthState.jsonDeserialize(credentials.serializedAuthState)
        suspendCancellableCoroutine { continuation ->
            val service = AuthorizationService(appContext)
            continuation.invokeOnCancellation { service.dispose() }
            authState.performActionWithFreshTokens(service) { accessToken, _, error ->
                scope.launch {
                    try {
                        if (error != null) throw IOException(error.errorDescription ?: error.error)
                        val token = accessToken?.takeIf(String::isNotBlank)
                            ?: throw IOException(appContext.getString(R.string.google_sign_in_token_error))
                        accountStore.saveGoogleIdentity(
                            credentials.copy(serializedAuthState = authState.jsonSerializeString()),
                        )
                        if (continuation.isActive) continuation.resume(token)
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(failure)
                    } finally {
                        service.dispose()
                    }
                }
            }
        }
    }

    fun signOut() {
        cancel()
        try {
            accountStore.clearGoogleIdentity()
            _identity.value = null
            _progress.value = GoogleOAuthProgress.Idle
        } catch (error: Exception) {
            _progress.value = GoogleOAuthProgress.Failed(
                appContext.getString(R.string.google_sign_in_storage_error, error.message.orEmpty()),
            )
        }
    }

    private suspend fun loadProfile(accessToken: String): GoogleProfile = withContext(Dispatchers.IO) {
        val connection = URL(USER_INFO_ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = NETWORK_TIMEOUT_MILLIS
            connection.readTimeout = NETWORK_TIMEOUT_MILLIS
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            val status = connection.responseCode
            if (status !in 200..299) {
                throw IOException(appContext.getString(R.string.google_sign_in_profile_http_error, status))
            }
            val json = Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject
            val subject = json["sub"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val email = json["email"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val displayName = json["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val emailVerified = json["email_verified"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            if (subject.isBlank() || email.isBlank() || emailVerified != true) {
                throw IOException(appContext.getString(R.string.google_sign_in_profile_incomplete))
            }
            GoogleProfile(subject, email, displayName.ifBlank { email })
        } finally {
            connection.disconnect()
        }
    }

    private fun fail(message: String) {
        expectedState = null
        disposeAuthorizationService()
        _progress.value = GoogleOAuthProgress.Failed(
            appContext.getString(R.string.google_sign_in_error, message),
        )
    }

    private fun redirectUri(): Uri =
        Uri.parse("${BuildConfig.GOOGLE_OAUTH_REDIRECT_SCHEME}:/oauth2redirect")

    private fun disposeAuthorizationService(service: AuthorizationService? = authorizationService) {
        if (service == null) return
        service.dispose()
        if (authorizationService === service) authorizationService = null
    }

    private data class GoogleProfile(val subject: String, val email: String, val displayName: String)

    private companion object {
        const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val USER_INFO_ENDPOINT = "https://openidconnect.googleapis.com/v1/userinfo"
        const val NETWORK_TIMEOUT_MILLIS = 15_000
    }
}

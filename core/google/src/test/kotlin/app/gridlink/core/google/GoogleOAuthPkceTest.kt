package app.gridlink.core.google

import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom

class GoogleOAuthPkceTest {

    private lateinit var server: MockWebServer
    private lateinit var pkce: GoogleOAuthPkce

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        pkce = GoogleOAuthPkce(
            httpClient = GoogleOAuthPkce.defaultHttpClient(),
            json = GoogleOAuthPkce.DefaultJson,
            authorizationEndpoint = server.url("/auth").toString(),
            tokenEndpoint = server.url("/token").toString(),
            revokeEndpoint = server.url("/revoke").toString(),
            secureRandom = SecureRandom(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `computeCodeChallenge matches RFC 7636 Appendix B test vector`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expected, GoogleOAuthPkce.computeCodeChallenge(verifier))
    }

    @Test
    fun `generateCodeVerifier returns RFC 7636 URL-safe verifier`() {
        val first = GoogleOAuthPkce.generateCodeVerifier()
        val second = GoogleOAuthPkce.generateCodeVerifier()
        assertEquals(43, first.length)
        assertTrue(first.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(first, second)
    }

    @Test
    fun `reverseClientIdRedirectUri formats valid Android client id`() {
        val uri = GoogleOAuthPkce.reverseClientIdRedirectUri("12345-abc.apps.googleusercontent.com")
        assertEquals("com.googleusercontent.apps.12345-abc:/oauth2redirect", uri)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reverseClientIdRedirectUri rejects invalid client id`() {
        GoogleOAuthPkce.reverseClientIdRedirectUri("not-a-google-client-id")
    }

    @Test
    fun `authorizationUrl carries PKCE offline consent and login hint`() {
        val session = pkce.createSession(
            clientId = "test-client.apps.googleusercontent.com",
            redirectUri = "com.googleusercontent.apps.test-client:/oauth2redirect",
        )
        val url = pkce.authorizationUrl(session, loginHint = "persona@gmail.com").toHttpUrl()
        assertEquals("test-client.apps.googleusercontent.com", url.queryParameter("client_id"))
        assertEquals("com.googleusercontent.apps.test-client:/oauth2redirect", url.queryParameter("redirect_uri"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals(GoogleOAuthPkce.IDENTITY_SCOPES, url.queryParameter("scope"))
        assertEquals(session.codeChallenge, url.queryParameter("code_challenge"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(session.state, url.queryParameter("state"))
        assertEquals("offline", url.queryParameter("access_type"))
        assertEquals("consent", url.queryParameter("prompt"))
        assertEquals("persona@gmail.com", url.queryParameter("login_hint"))
    }

    @Test
    fun `validateCallbackUri handles authorized denied and invalid states`() {
        val session = pkce.createSession(
            clientId = "test-client.apps.googleusercontent.com",
            redirectUri = "com.googleusercontent.apps.test-client:/oauth2redirect",
        )

        val ok = pkce.validateCallbackUri(
            session,
            "com.googleusercontent.apps.test-client:/oauth2redirect?state=${session.state}&code=auth-code-1",
        )
        assertEquals(GoogleCallbackResult.Authorized("auth-code-1"), ok)

        val denied = pkce.validateCallbackUri(
            session,
            "com.googleusercontent.apps.test-client:/oauth2redirect" +
                "?state=${session.state}&error=access_denied&error_description=Cancelled%20by%20user",
        )
        assertEquals(GoogleCallbackResult.Denied("access_denied", "Cancelled by user"), denied)

        val mismatch = pkce.validateCallbackUri(
            session,
            "com.googleusercontent.apps.test-client:/oauth2redirect?state=wrong-state&code=auth-code-1",
        )
        assertTrue(mismatch is GoogleCallbackResult.Invalid)

        val missingCode = pkce.validateCallbackUri(
            session,
            "com.googleusercontent.apps.test-client:/oauth2redirect?state=${session.state}",
        )
        assertTrue(missingCode is GoogleCallbackResult.Invalid)
    }

    @Test
    fun `exchangeCode posts PKCE form and parses tokens`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "access_token": "AT-secret-1",
                      "refresh_token": "RT-secret-1",
                      "expires_in": 3599,
                      "token_type": "Bearer",
                      "id_token": "ID-secret-1",
                      "scope": "openid email profile"
                    }
                    """.trimIndent(),
                ),
        )
        val session = pkce.createSession(
            clientId = "test-client.apps.googleusercontent.com",
            redirectUri = "com.googleusercontent.apps.test-client:/oauth2redirect",
        )

        val tokens = pkce.exchangeCode(session, "AUTH-CODE-99")
        val request = server.takeRequest()
        val body = request.body.readUtf8()

        assertEquals("POST", request.method)
        assertEquals("/token", request.path)
        assertTrue(body.contains("grant_type=authorization_code"))
        assertTrue(body.contains("code=AUTH-CODE-99"))
        assertTrue(body.contains("client_id=test-client.apps.googleusercontent.com"))
        assertTrue(body.contains("code_verifier=${session.codeVerifier}"))
        assertEquals("AT-secret-1", tokens.accessToken)
        assertEquals("RT-secret-1", tokens.refreshToken)
        assertEquals(3599L, tokens.expiresIn)
        assertFalse(tokens.toString().contains("AT-secret-1"))
        assertFalse(tokens.toString().contains("RT-secret-1"))
        assertFalse(tokens.toString().contains("ID-secret-1"))
        assertFalse(session.toString().contains(session.codeVerifier))
        assertFalse(session.toString().contains(session.state))
    }

    @Test
    fun `refresh posts refresh_token grant and handles oauth error without leaking secrets`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"AT-new","expires_in":3600,"token_type":"Bearer"}"""),
        )
        val refreshed = pkce.refresh("RT-old-secret", "client-1.apps.googleusercontent.com")
        val okBody = server.takeRequest().body.readUtf8()
        assertTrue(okBody.contains("grant_type=refresh_token"))
        assertTrue(okBody.contains("refresh_token=RT-old-secret"))
        assertTrue(okBody.contains("client_id=client-1.apps.googleusercontent.com"))
        assertEquals("AT-new", refreshed.accessToken)

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"invalid_grant","error_description":"Token has been revoked"}"""),
        )
        val failure = runCatching {
            pkce.refresh("RT-revoked-secret", "client-1.apps.googleusercontent.com")
        }.exceptionOrNull() as GoogleOAuthException
        assertEquals(400, failure.httpCode)
        assertEquals("invalid_grant", failure.oauthError)
        assertFalse(failure.message.orEmpty().contains("RT-revoked-secret"))
    }

    @Test
    fun `exchangeCode throws typed exception on invalid JSON`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
        val session = pkce.createSession(
            clientId = "test-client.apps.googleusercontent.com",
            redirectUri = "com.googleusercontent.apps.test-client:/oauth2redirect",
        )
        val failure = runCatching { pkce.exchangeCode(session, "CODE-1") }.exceptionOrNull()
        assertTrue(failure is GoogleOAuthException)
    }

    @Test
    fun `revoke returns true on 200 and false on 400 invalid token`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))
        assertTrue(pkce.revoke("AT-1"))
        val first = server.takeRequest()
        assertEquals("/revoke", first.path)
        assertEquals("token=AT-1", first.body.readUtf8())

        server.enqueue(MockResponse().setResponseCode(400))
        assertFalse(pkce.revoke("AT-expired"))

        server.enqueue(MockResponse().setResponseCode(500))
        val failure = runCatching { pkce.revoke("AT-err") }.exceptionOrNull()
        assertTrue(failure is GoogleOAuthException)
        assertEquals(500, (failure as GoogleOAuthException).httpCode)
    }
}

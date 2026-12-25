package app.gridlink.core.google

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GoogleHttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: GoogleHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = GoogleHttpClient(
            baseUrl = server.url("/api/v1/").toString(),
            tokenProvider = { "bearer-token-secret" },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `get sends bearer authorization header and query parameters`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))

        val response = client.get("items/list", mapOf("pageSize" to "25"))
        val request = server.takeRequest()

        assertEquals("""{"ok":true}""", response)
        assertEquals("GET", request.method)
        assertEquals("/api/v1/items/list?pageSize=25", request.path)
        assertEquals("Bearer bearer-token-secret", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Accept"))
    }

    @Test
    fun `post put patch and delete send expected methods and JSON bodies`() = runTest {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(200).setBody("{}")) }

        client.postJson("items", """{"a":1}""")
        assertEquals("POST", server.takeRequest().method)

        client.putJson("items/1", """{"a":2}""")
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("""{"a":2}""", put.body.readUtf8())

        client.patchJson("items/1", """{"a":3}""")
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("""{"a":3}""", patch.body.readUtf8())

        client.delete("items/1")
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun `http 429 parses Retry-After and Google error envelope without leaking token`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("Retry-After", "42")
                .setBody(
                    """
                    {
                      "error": {
                        "code": 429,
                        "message": "Quota exceeded",
                        "errors": [{"reason": "rateLimitExceeded"}]
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val failure = runCatching { client.get("items") }.exceptionOrNull() as GoogleApiException
        assertEquals(429, failure.httpCode)
        assertEquals(42L, failure.retryAfterSeconds)
        assertEquals("rateLimitExceeded", failure.apiReason)
        assertTrue(failure.message.orEmpty().contains("Quota exceeded"))
        assertFalse(failure.message.orEmpty().contains("bearer-token-secret"))
    }

    @Test
    fun `http 401 and 410 surface typed status codes`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"status":"UNAUTHENTICATED","message":"Invalid Credentials"}}"""),
        )
        val unauth = runCatching { client.get("items") }.exceptionOrNull() as GoogleApiException
        assertEquals(401, unauth.httpCode)
        assertEquals("UNAUTHENTICATED", unauth.apiReason)

        server.enqueue(MockResponse().setResponseCode(410))
        val gone = runCatching { client.get("items") }.exceptionOrNull() as GoogleApiException
        assertEquals(410, gone.httpCode)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank token fails before hitting the network`() = runTest {
        val blankClient = GoogleHttpClient(
            baseUrl = server.url("/").toString(),
            tokenProvider = { "" },
        )
        blankClient.get("items")
    }
}

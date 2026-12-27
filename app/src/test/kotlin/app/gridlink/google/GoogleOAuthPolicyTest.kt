package app.gridlink.google

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleOAuthPolicyTest {
    @Test
    fun requestsOnlyIdentityScopes() {
        assertEquals(listOf("openid", "email", "profile"), GoogleOAuthPolicy.scopes)
    }

    @Test
    fun validatesGoogleClientIdsAndDerivesTheirRedirectScheme() {
        val clientId = "123456789-example.apps.googleusercontent.com"

        assertTrue(GoogleOAuthPolicy.isClientIdValid(clientId))
        assertEquals("com.googleusercontent.apps.123456789-example", GoogleOAuthPolicy.redirectScheme(clientId))
        assertFalse(GoogleOAuthPolicy.isClientIdValid("not-a-google-client-id"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesRedirectSchemesForInvalidClientIds() {
        GoogleOAuthPolicy.redirectScheme("not-a-google-client")
    }
}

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
    fun validatesGoogleClientIds() {
        val clientId = "123456789-example.apps.googleusercontent.com"

        assertTrue(GoogleOAuthPolicy.isClientIdValid(clientId))
        assertFalse(GoogleOAuthPolicy.isClientIdValid("not-a-google-client-id"))
    }
}

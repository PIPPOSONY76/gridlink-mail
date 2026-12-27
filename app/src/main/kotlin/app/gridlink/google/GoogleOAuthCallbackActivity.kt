package app.gridlink.google

import android.app.Activity
import android.os.Bundle
import app.gridlink.container

class GoogleOAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val signIn = application.container.googleOAuthSignIn
        when (intent.action) {
            ACTION_COMPLETE -> signIn.onAuthorizationResult(intent)
            ACTION_CANCEL -> signIn.onAuthorizationCancelled()
        }
        finish()
    }

    companion object {
        const val ACTION_COMPLETE = "app.gridlink.google.OAUTH_COMPLETE"
        const val ACTION_CANCEL = "app.gridlink.google.OAUTH_CANCEL"
    }
}

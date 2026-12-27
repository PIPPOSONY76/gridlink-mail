package app.gridlink.google

internal object GoogleOAuthPolicy {
    val scopes = listOf("openid", "email", "profile")

    private const val CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"

    fun isClientIdValid(clientId: String): Boolean =
        clientId.endsWith(CLIENT_ID_SUFFIX) && clientId.removeSuffix(CLIENT_ID_SUFFIX).isNotBlank()
}

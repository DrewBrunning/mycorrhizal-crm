package com.mycorrhizal.crm.e2e

/** The login screen's text in the language the suite is currently running in. */
internal data class LoginFormLabels(
    val signIn: String,
    val server: String,
    val chooseServer: String,
    val addServer: String,
    val serverUrl: String,
    val add: String,
    val username: String,
    val password: String,
    val submit: String
)

/** The default English form; every suite except [LocalizedErrorE2eTest] uses it. */
internal val ENGLISH_LOGIN_FORM = LoginFormLabels(
    signIn = "Sign in",
    server = "Server",
    chooseServer = "Choose a server",
    addServer = "Add a server",
    serverUrl = "Server URL",
    add = "Add",
    username = "Username or email",
    password = "Password",
    submit = "Sign in"
)

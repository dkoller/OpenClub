package org.openclub.api

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.openclub.api.auth.*
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.RetentionCleanup
import org.openclub.api.notifications.HttpPushSender
import org.openclub.api.notifications.MailConfig
import org.openclub.api.notifications.MailWorker
import org.openclub.api.notifications.Notifier
import org.openclub.api.notifications.PushConfig
import org.openclub.api.notifications.SmtpMailer

fun main() {
    val environment = System.getenv()
    val authConfig = OidcRuntimeConfig.fromEnvironment(environment)
    require(authConfig == null || !environment["DB_URL"].isNullOrBlank()) {
        "OIDC authentication requires a PostgreSQL session database"
    }
    val database = DatabaseRuntime.openIfConfigured(environment)
    // Email (OpenAPI 1.19.0): only with an SMTP server, a database and a browser origin for the links in messages.
    val mail = MailConfig.fromEnvironment(environment)
    require(mail == null || (database != null && authConfig != null)) { "Email notifications need the database and OIDC settings" }
    // Push (OpenAPI 1.33.0): optional, alone or with email.
    val push = PushConfig.fromEnvironment(environment)
    require(push == null || (database != null && authConfig != null)) { "Push notifications need the database and OIDC settings" }
    val notifier = if ((mail != null || push != null) && authConfig != null) Notifier(mail, authConfig.browserOrigin, push) else Notifier.DISABLED
    var cleanup: Job? = null
    var retention: Job? = null
    var mailer: Job? = null
    try {
        // Wrong provider metadata fails the start; a provider that is only unavailable does not (OidcProvider).
        // Discovery runs before starting Netty, not on a request event loop.
        val login = authConfig?.let { config ->
            val provider = OidcProvider { OidcProviderDiscovery(config.settings).load() }
            provider.availableAtStart()
            PostgresBrowserLogin(requireNotNull(database), config, provider)
        }
        if (login != null) {
            cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                AuthRecordCleanup.run(requireNotNull(database))
            }
        }
        if (database != null) {
            retention = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                RetentionCleanup.run(database)
            }
        }
        if ((mail != null || push != null) && database != null) {
            mailer = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                MailWorker.run(database, notifier, mail?.let(::SmtpMailer), push?.let { HttpPushSender(it) })
            }
        }
        val port = environment["PORT"]?.toIntOrNull() ?: 8080
        embeddedServer(Netty, port = port, host = "0.0.0.0") {
            module(login, authConfig?.cookies,
                authConfig?.let { PostgresBrowserSessions(requireNotNull(database)) },
                authConfig?.browserOrigin,
                database = database, notifier = notifier, buildId = environment["OPENCLUB_BUILD_ID"].orEmpty())
        }.start(wait = true)
    } finally {
        runBlocking { cleanup?.cancelAndJoin(); retention?.cancelAndJoin(); mailer?.cancelAndJoin() }
        database?.close()
    }
}

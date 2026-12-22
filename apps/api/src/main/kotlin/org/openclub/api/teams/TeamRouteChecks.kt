package org.openclub.api.teams

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.refuse

// What the team routes check before they read any input, so a caller without the right never learns what input is
// expected: an active membership, or a team capability on some team. The services check the team or event itself.

/** [readSession], then an active membership (403). */
internal suspend fun ApplicationCall.readAsMember(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, database: DatabaseRuntime, block: suspend (ActiveSession) -> Unit,
) = readSession(sessions, cookies) { actor -> ifMember(actor, database) { block(actor) } }

/** [readSession], then VIEW_TEAMS or MANAGE_TEAMS for some team (403). */
internal suspend fun ApplicationCall.readAsTeamViewer(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, database: DatabaseRuntime, block: suspend (ActiveSession) -> Unit,
) = readSession(sessions, cookies) { actor -> ifHolding(actor, database, Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS) { block(actor) } }

/** [readSession], then MANAGE_TEAMS for some team (403). */
internal suspend fun ApplicationCall.readAsTeamManager(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, database: DatabaseRuntime, block: suspend (ActiveSession) -> Unit,
) = readSession(sessions, cookies) { actor -> ifHolding(actor, database, Capability.MANAGE_TEAMS) { block(actor) } }

/** [guarded] (session, Origin, CSRF), then an active membership (403). */
internal suspend fun ApplicationCall.changeAsMember(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, origin: String, database: DatabaseRuntime, block: suspend (ActiveSession) -> Unit,
) = guarded(sessions, cookies, origin, database, null) { actor -> ifMember(actor, database) { block(actor) } }

/** [guarded] (session, Origin, CSRF), then MANAGE_TEAMS for some team (403). */
internal suspend fun ApplicationCall.changeAsTeamManager(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, origin: String, database: DatabaseRuntime, block: suspend (ActiveSession) -> Unit,
) = guarded(sessions, cookies, origin, database, null) { actor -> ifHolding(actor, database, Capability.MANAGE_TEAMS) { block(actor) } }

private suspend fun ApplicationCall.ifMember(actor: ActiveSession, database: DatabaseRuntime, block: suspend () -> Unit) =
    if (database.onDatabaseThread { TeamEvents(it).isMember(actor.accountId) }) block()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

private suspend fun ApplicationCall.ifHolding(
    actor: ActiveSession, database: DatabaseRuntime, vararg capabilities: Capability, block: suspend () -> Unit,
) = if (database.onDatabaseThread { TeamEvents(it).holdsSomeTeamCapability(actor.accountId, *capabilities) }) block()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

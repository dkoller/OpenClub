package org.openclub.api

import org.openclub.api.auth.*
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.club.installSingleClubRoutes
import org.openclub.api.club.installClubNameRoutes
import org.openclub.api.club.installClubLookRoutes
import org.openclub.api.club.installClubPlayerPolicyRoutes
import org.openclub.api.members.installMemberHttpRoutes
import org.openclub.api.members.installGrantHttpRoutes
import org.openclub.api.members.installGuardianHttpRoutes
import org.openclub.api.members.installMyProfileHttpRoutes
import org.openclub.api.calendar.installCalendarHttpRoutes
import org.openclub.api.notifications.Notifier
import org.openclub.api.notifications.installNotificationHttpRoutes
import org.openclub.api.notifications.installPushHttpRoutes
import org.openclub.api.notifications.installEmailFailureHttpRoutes
import org.openclub.api.auth.installSignInHttpRoutes
import org.openclub.api.venues.installVenueHttpRoutes
import org.openclub.api.fees.installHelperDutyHttpRoutes
import org.openclub.api.join.installJoinRequestHttpRoutes
import org.openclub.api.teams.installAbsenceHttpRoutes
import org.openclub.api.teams.installRideHttpRoutes
import org.openclub.api.teams.installEventShiftHttpRoutes
import org.openclub.api.teams.installEventAnswerHttpRoutes
import org.openclub.api.teams.installTeamEventHttpRoutes
import org.openclub.api.fees.installFeeHttpRoutes
import org.openclub.api.fees.installQrBillHttpRoutes
import org.openclub.api.members.installMemberListHttpRoutes
import org.openclub.api.announcements.installAnnouncementHttpRoutes
import org.openclub.api.members.installMemberDetailsHttpRoute
import org.openclub.api.members.installMemberErasureHttpRoute
import org.openclub.api.members.installMemberInvitationHttpRoutes
import org.openclub.api.members.installMemberRoleHttpRoutes
import org.openclub.api.teams.installTeamHttpRoutes
import org.openclub.api.teams.installTeamMemberHttpRoutes

import io.ktor.server.application.Application

internal fun Application.module(
    login: BrowserLoginOperations? = null,
    cookiePolicy: AuthCookiePolicy? = null,
    sessions: BrowserSessionOperations? = null,
    publicOrigin: String? = null,
    authAdmission: AuthAdmissionLimiter = AuthAdmissionLimiter(),
    database: DatabaseRuntime? = null,
    notifier: Notifier = Notifier.DISABLED,
    buildId: String = "",
) {
    installPublicRoutes(database, buildId)
    if (login != null) installBrowserLogin(login, requireNotNull(cookiePolicy), authAdmission)
    if (sessions != null) installSessionRoutes(sessions, requireNotNull(cookiePolicy), requireNotNull(publicOrigin))
    if (sessions != null && database != null) {
        val cookies = requireNotNull(cookiePolicy)
        val origin = requireNotNull(publicOrigin)
        installSingleClubRoutes(sessions, cookies, database)
        installClubNameRoutes(sessions, cookies, origin, database)
        installClubLookRoutes(sessions, cookies, origin, database)
        installClubPlayerPolicyRoutes(sessions, cookies, origin, database)
        installMemberHttpRoutes(sessions, cookies, origin, database)
        installTeamHttpRoutes(sessions, cookies, database, origin)
        installTeamMemberHttpRoutes(sessions, cookies, database, origin)
        installGrantHttpRoutes(sessions, cookies, origin, database)
        installMemberRoleHttpRoutes(sessions, cookies, origin, database)
        installMemberInvitationHttpRoutes(sessions, cookies, origin, database, authAdmission, notifier.invitations)
        installMemberErasureHttpRoute(sessions, cookies, origin, database)
        installMemberDetailsHttpRoute(sessions, cookies, database)
        installGuardianHttpRoutes(sessions, cookies, origin, database)
        installMyProfileHttpRoutes(sessions, cookies, origin, database)
        installTeamEventHttpRoutes(sessions, cookies, origin, database, notifier)
        installEventAnswerHttpRoutes(sessions, cookies, origin, database, notifier)
        installEventShiftHttpRoutes(sessions, cookies, origin, database)
        installAbsenceHttpRoutes(sessions, cookies, origin, database)
        installRideHttpRoutes(sessions, cookies, origin, database, notifier)
        installJoinRequestHttpRoutes(sessions, cookies, origin, database, notifier.invitations)
        installCalendarHttpRoutes(sessions, cookies, origin, database)
        installFeeHttpRoutes(sessions, cookies, origin, database)
        installQrBillHttpRoutes(sessions, cookies, origin, database)
        installMemberListHttpRoutes(sessions, cookies, origin, database)
        installAnnouncementHttpRoutes(sessions, cookies, origin, database, notifier)
        installNotificationHttpRoutes(sessions, cookies, origin, database, notifier)
        installVenueHttpRoutes(sessions, cookies, origin, database)
        installHelperDutyHttpRoutes(sessions, cookies, origin, database)
        installPushHttpRoutes(sessions, cookies, origin, database, notifier.push)
        installSignInHttpRoutes(sessions, cookies, origin, database)
        installEmailFailureHttpRoutes(sessions, cookies, origin, database)
    }
}

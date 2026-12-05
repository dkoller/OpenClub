/**
 * Compile-time check that the web app's own types still match the API contract (application review item 7,
 * approved 2026-11-29). `generated/api.d.ts` is produced from `docs/contracts/openapi-v1.yaml` by
 * `dev/api-types` and is not committed; `pnpm check:contract` type-checks this file against it in CI.
 *
 * - `Reads<'operationId', Type>`: every success answer of that operation can be read as `Type`, so a field the web app
 *   relies on cannot disappear, be renamed, turn optional or nullable, or change type without this failing.
 * - `Sends<'operationId', Type>`: what the web app sends is a valid request body for that operation.
 *
 * Nothing here runs or ships: the file is outside the build's tsconfig.
 */
import type { operations } from './generated/api'
import type { Absence } from './absences'
import type { Announcement } from './announcements'
import type { BulkInput } from './bulkEvents'
import type { EmailFailure } from './emailFailures'
import type { AttendanceList, AttendanceStatistics, EventInput, MyEvent, TeamEvent } from './events'
import type { Fee, FeePeriod, MarkedPaid, MyFee, PaymentDetails, PaymentDetailsInput, PeriodAmounts } from './fees'
import type { GrantHolder } from './grants'
import type { HelperDutyOverview, MyHelperDuty } from './helperDuty'
import type { BulkInvitations, Invitation, InvitationOptions } from './invitations'
import type { Accepted, Application, JoinForm, JoinRequest } from './joinRequests'
import type { ArchivedMember, Member } from './members'
import type { MemberDetails } from './memberDetails'
import type { ImportResult } from './memberList'
import type { MyProfile } from './myProfile'
import type { NotificationStatus } from './notifications'
import type { JsCheck, Presence } from './presence'
import type { PublicName } from './publicMembers'
import type { PublicClub } from './publicClub'
import type { ColourInput } from './clubLook'
import type { PushStatus } from './push'
import type { RideInput, RideList } from './rides'
import type { RoleHolder } from './roles'
import type { ShiftInput, ShiftList, UnfilledList } from './shifts'
import type { SignIn } from './signIns'
import type { BulkAssignment, Team } from './teams'
import type { Booking, Venue } from './venues'

type Json<R> = R extends { content: { 'application/json': infer B } } ? B : never
/** The JSON bodies of an operation's 2xx answers. */
type Success<O extends keyof operations> = {
  [S in keyof operations[O]['responses']]: S extends 200 | 201 | 202 ? Json<operations[O]['responses'][S]> : never
}[keyof operations[O]['responses']]
type RequestBody<O extends keyof operations> =
  operations[O] extends { requestBody?: { content: { 'application/json': infer B } } } ? B : never

/** An operation with no JSON answer or body yields `never`, which would pass silently, so it fails instead. */
type Reads<O extends keyof operations, T> = [Success<O>] extends [never] ? false : [Success<O>] extends [T] ? true : false
type Sends<O extends keyof operations, T> = [RequestBody<O>] extends [never] ? false : [T] extends [RequestBody<O>] ? true : false
type Expect<T extends true> = T

export type ContractCheck = [
  // Member side
  Expect<Reads<'listMyEvents', { items: MyEvent[]; truncated: boolean }>>,
  Expect<Reads<'readPublicClubName', PublicClub>>,
  Expect<Sends<'setClubColour', ColourInput>>,
  Expect<Reads<'readMyEvent', MyEvent>>,
  Expect<Reads<'listMyAbsences', { items: Absence[] }>>,
  Expect<Reads<'listMyAnnouncements', { items: Announcement[] }>>,
  Expect<Reads<'getMyProfile', MyProfile>>,
  Expect<Reads<'getMyNotificationSettings', NotificationStatus>>,
  Expect<Reads<'getMyPush', PushStatus>>,
  Expect<Reads<'listMySignIns', { items: SignIn[] }>>,
  Expect<Reads<'endMyOtherSignIns', { ended: number }>>,
  Expect<Reads<'getMyHelperDuty', MyHelperDuty>>,
  Expect<Reads<'listMyFees', { items: MyFee[] }>>,
  Expect<Reads<'answerOpenEvents', { answered: number; skipped: number }>>,
  Expect<Reads<'listPublicMemberNames', PublicName[]>>,
  Expect<Reads<'getJoinRequestForm', JoinForm>>,
  Expect<Sends<'submitJoinRequest', Application & { acceptedPrivacyNotice: true; website: string }>>,
  // Teams and events
  Expect<Reads<'listLocalTeams', { items: Team[] }>>,
  Expect<Sends<'assignTeamMembersInBulk', { memberIds: string[]; fromTeamId: string | null }>>,
  Expect<Reads<'assignTeamMembersInBulk', BulkAssignment>>,
  Expect<Reads<'listTeamEvents', { items: TeamEvent[] }>>,
  Expect<Sends<'createTeamEvents', EventInput>>,
  Expect<Reads<'listEventAttendance', AttendanceList>>,
  Expect<Reads<'getTeamAttendanceStatistics', AttendanceStatistics>>,
  Expect<Reads<'remindMissingAnswers', { reminded: number }>>,
  Expect<Reads<'getEventPresence', Presence>>,
  Expect<Reads<'checkTeamJsAttendance', JsCheck>>,
  Expect<Reads<'listEventRides', RideList>>,
  Expect<Sends<'offerRide', RideInput>>,
  Expect<Reads<'listEventShifts', ShiftList>>,
  Expect<Sends<'createEventShift', ShiftInput>>,
  Expect<Reads<'listUnfilledShifts', UnfilledList>>,
  Expect<Sends<'changeEventsInBulk', BulkInput & { preview: boolean }>>,
  Expect<Reads<'changeEventsInBulk', { matched: number; changed: number }>>,
  Expect<Reads<'sendCoachMessage', { members: number }>>,
  Expect<Reads<'listVenues', { items: Venue[] }>>,
  Expect<Reads<'listAllVenueBookings', { items: Booking[] }>>,
  // Administration
  Expect<Reads<'listLocalMembers', { items: Member[] }>>,
  Expect<Reads<'listArchivedLocalMembers', { items: ArchivedMember[] }>>,
  Expect<Reads<'getLocalMemberDetails', MemberDetails>>,
  Expect<Reads<'importMemberList', ImportResult>>,
  Expect<Reads<'listRoleHolders', { items: RoleHolder[] }>>,
  Expect<Reads<'listGrantOverview', { items: GrantHolder[] }>>,
  Expect<Reads<'listJoinRequests', { items: JoinRequest[] }>>,
  Expect<Reads<'acceptJoinRequest', Accepted>>,
  Expect<Reads<'createLocalMemberInvitation', Invitation>>,
  Expect<Sends<'createLocalMemberInvitation', InvitationOptions>>,
  Expect<Reads<'inviteAllByEmail', BulkInvitations>>,
  Expect<Reads<'listFeePeriods', { items: FeePeriod[] }>>,
  Expect<Reads<'listFees', { items: Fee[] }>>,
  Expect<Sends<'createFeePeriod', { name: string; dueDate: string } & PeriodAmounts>>,
  Expect<Sends<'markFeesPaidFromBankFile', { payments: { reference: string; paidOn: string }[] }>>,
  Expect<Reads<'markFeesPaidFromBankFile', MarkedPaid>>,
  Expect<Reads<'getPaymentDetails', PaymentDetails>>,
  Expect<Sends<'setPaymentDetails', PaymentDetailsInput>>,
  Expect<Reads<'getHelperDuty', HelperDutyOverview>>,
  Expect<Reads<'listEmailFailures', { items: EmailFailure[] }>>,
]

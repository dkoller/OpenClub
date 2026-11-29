import { refusal } from './api'
import { formatRange } from './dates'
import type { Language } from './language'
/** Trainings and events (OpenAPI 1.10.0). */
export type EventKind = 'TRAINING' | 'MATCH' | 'OTHER'

export type AttendanceResponse = 'YES' | 'NO' | 'MAYBE'
export type Counts = { yes: number; no: number; maybe: number }
export type TeamEvent = {
  id: string; teamId: string; teamName: string; kind: EventKind; title: string
  startsAt: string; endsAt: string; location: string | null; notes: string | null; cancelled: boolean; counts: Counts
  /** The booked field or hall (OpenAPI 1.30.0). */
  venueId: string | null; venueName: string | null
  /** No answers after this (OpenAPI 1.39.0). */
  answersUntil: string | null
}
/** A person's own squad status for a match with a saved squad (OpenAPI 1.28.0); meeting details only when called. */
export type OwnSquad = { called: boolean; meetAt: string | null; meetingPoint: string | null }
export type MyEvent = TeamEvent & {
  /** `note`: the person's own note with the answer, or their absence's (OpenAPI 1.39.0). */
  for: { id: string; firstName: string; response: AttendanceResponse | null; note: string | null; squad: OwnSquad | null }[]
}

export type EventInput = {
  kind: EventKind; title: string; startsAt: string; endsAt: string; location: string; notes: string; venueId?: string
  answersUntil?: string
}

const eventKeys = ['id', 'teamId', 'teamName', 'kind', 'title', 'startsAt', 'endsAt', 'location', 'notes', 'cancelled', 'counts', 'venueId', 'venueName', 'answersUntil']
const text = (value: unknown) => typeof value === 'string'
const textOrNull = (value: unknown) => value === null || typeof value === 'string'
const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value)
const count = (value: unknown) => typeof value === 'number' && Number.isInteger(value) && value >= 0
const isResponse = (value: unknown) => value === null || value === 'YES' || value === 'NO' || value === 'MAYBE'
function isCounts(value: unknown): value is Counts {
  return record(value) && Object.keys(value).length === 3 && count(value.yes) && count(value.no) && count(value.maybe)
}

function isEvent(value: unknown, extra: string[]): value is TeamEvent {
  if (!record(value)) return false
  const keys = [...eventKeys, ...extra]
  return Object.keys(value).length === keys.length && keys.every(key => key in value) &&
    text(value.id) && text(value.teamId) && text(value.teamName) &&
    (value.kind === 'TRAINING' || value.kind === 'MATCH' || value.kind === 'OTHER') && text(value.title) &&
    text(value.startsAt) && !Number.isNaN(Date.parse(value.startsAt as string)) &&
    text(value.endsAt) && !Number.isNaN(Date.parse(value.endsAt as string)) &&
    textOrNull(value.location) && textOrNull(value.notes) && typeof value.cancelled === 'boolean' && isCounts(value.counts) &&
    textOrNull(value.venueId) && textOrNull(value.venueName) && textOrNull(value.answersUntil)
}

function isMyEvent(value: unknown): value is MyEvent {
  return isEvent(value, ['for']) && Array.isArray((value as MyEvent).for) && (value as MyEvent).for.every(person =>
    record(person) && Object.keys(person).length === 5 && text(person.id) && text(person.firstName) &&
    isResponse(person.response) && textOrNull(person.note) && (person.squad === null || (record(person.squad) && Object.keys(person.squad).length === 3 &&
      typeof person.squad.called === 'boolean' && textOrNull(person.squad.meetAt) && textOrNull(person.squad.meetingPoint))))
}

async function readJson(path: string, request: typeof fetch): Promise<Record<string, unknown> | 'denied'> {
  const response = await request(path, { credentials: 'same-origin', cache: 'no-store' })
  if (response.status === 401 || response.status === 403) return 'denied'
  if (!response.ok) throw new Error('Events unavailable')
  const body: unknown = await response.json()
  if (!record(body) || !Array.isArray(body.items) || typeof body.truncated !== 'boolean') throw new Error('Invalid events')
  return body
}

/** The next eight weeks of the signed-in member's own and their children's events. */
export async function readMyEvents(request: typeof fetch = fetch): Promise<{ items: MyEvent[]; truncated: boolean } | 'denied'> {
  const body = await readJson('/api/v1/me/events', request)
  if (body === 'denied') return body
  if (!(body.items as unknown[]).every(isMyEvent)) throw new Error('Invalid events')
  return { items: body.items as MyEvent[], truncated: body.truncated as boolean }
}

/**
 * One event of My schedule (OpenAPI 1.42.0), at any time; null when it is not (or no longer) one of the caller's
 * people's events: the server answers 404 for both.
 */
export async function readMyEvent(eventId: string, request: typeof fetch = fetch): Promise<MyEvent | null | 'denied'> {
  const response = await request('/api/v1/me/events/' + encodeURIComponent(eventId), { credentials: 'same-origin', cache: 'no-store' })
  if (response.status === 401 || response.status === 403) return 'denied'
  if (response.status === 404) return null
  if (!response.ok) throw new Error('Event unavailable')
  const body: unknown = await response.json()
  if (!isMyEvent(body)) throw new Error('Invalid event')
  return body
}

/** A team's events; without [range] the server's default (from now, eight weeks ahead). */
export async function readTeamEvents(teamId: string, request: typeof fetch = fetch, range?: { from: Date; to: Date }):
  Promise<{ items: TeamEvent[]; truncated: boolean; canManage: boolean } | 'denied'> {
  const query = range ? `?from=${encodeURIComponent(range.from.toISOString())}&to=${encodeURIComponent(range.to.toISOString())}` : ''
  const body = await readJson('/api/v1/teams/' + encodeURIComponent(teamId) + '/events' + query, request)
  if (body === 'denied') return body
  if (!(body.items as unknown[]).every(item => isEvent(item, [])) || typeof body.canManage !== 'boolean') {
    throw new Error('Invalid events')
  }
  return { items: body.items as TeamEvent[], truncated: body.truncated as boolean, canManage: body.canManage }
}

/** `taken`: the field or hall is booked by another event at that time (OpenAPI 1.30.0). */
export type VenueClash = { teamName: string; title: string; startsAt: string }
export type EventOutcome = 'ok' | 'invalid' | 'denied' | 'not-found' | { taken: VenueClash }

async function write(path: string, method: 'POST' | 'PUT' | 'DELETE', csrfToken: string, body: object | undefined,
  request: typeof fetch): Promise<EventOutcome> {
  const response = await request(path, {
    method, credentials: 'same-origin',
    headers: { 'X-CSRF-Token': csrfToken, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  })
  if (response.ok) return 'ok'
  if (response.status === 400) return 'invalid'
  if (response.status === 401 || response.status === 403) return 'denied'
  if (response.status === 404) return 'not-found'
  if (response.status === 409) {
    const body: unknown = await response.json().catch(() => null)
    const clash = record(body) && record(body.clash) ? body.clash : null
    if (clash && text(clash.teamName) && text(clash.title) && text(clash.startsAt)) return { taken: clash as VenueClash }
  }
  throw new Error('Request failed')
}

function eventBody(input: EventInput) {
  return {
    kind: input.kind, title: input.title.trim(), startsAt: input.startsAt, endsAt: input.endsAt,
    ...(input.location.trim() ? { location: input.location.trim() } : {}),
    ...(input.notes.trim() ? { notes: input.notes.trim() } : {}),
    ...(input.venueId ? { venueId: input.venueId } : {}),
    ...(input.answersUntil ? { answersUntil: input.answersUntil } : {}),
  }
}

/**
 * Creates the event and, with [repeatWeeklyUntil], its copies every [every] weeks (1–4, OpenAPI 1.40.0) in the
 * browser's time zone.
 */
export function createEvents(teamId: string, input: EventInput, repeatWeeklyUntil: string, csrfToken: string,
  request: typeof fetch = fetch, timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone, every = 1) {
  return write('/api/v1/teams/' + encodeURIComponent(teamId) + '/events', 'POST', csrfToken,
    { ...eventBody(input), ...(repeatWeeklyUntil ? { repeatWeeklyUntil, timeZone, ...(every > 1 ? { repeatEveryWeeks: every } : {}) } : {}) }, request)
}

export function replaceEvent(eventId: string, input: EventInput, cancelled: boolean, csrfToken: string,
  request: typeof fetch = fetch) {
  return write('/api/v1/events/' + encodeURIComponent(eventId), 'PUT', csrfToken, { ...eventBody(input), cancelled }, request)
}

export function deleteEvent(eventId: string, csrfToken: string, request: typeof fetch = fetch) {
  return write('/api/v1/events/' + encodeURIComponent(eventId), 'DELETE', csrfToken, undefined, request)
}

const pad = (value: number) => String(value).padStart(2, '0')

/** The local date and times of a form as absolute instants; null when the end is not after the start. */
export function instants(date: string, start: string, end: string): { startsAt: string; endsAt: string } | null {
  const from = new Date(`${date}T${start}`)
  const to = new Date(`${date}T${end}`)
  if (Number.isNaN(from.getTime()) || Number.isNaN(to.getTime()) || to <= from) return null
  return { startsAt: from.toISOString(), endsAt: to.toISOString() }
}

/**
 * Every copy of a repeated event (OpenAPI 1.40.0): the same local times every [every] weeks from [date] up to and
 * including [until], at most 52, as the server creates them. Without [until] only the first.
 */
export function seriesInstants(date: string, start: string, end: string, until: string, every = 1): { startsAt: string; endsAt: string }[] {
  const first = instants(date, start, end)
  if (!first) return []
  const copies = [first]
  for (let week = every; until && copies.length < 52; week += every) {
    const day = new Date(`${date}T00:00`)
    day.setDate(day.getDate() + 7 * week)
    const local = `${day.getFullYear()}-${pad(day.getMonth() + 1)}-${pad(day.getDate())}`
    if (local > until) break
    const copy = instants(local, start, end)
    if (copy) copies.push(copy)
  }
  return copies
}

/** An event's local date and times for the edit form. */
export function localParts(event: Pick<TeamEvent, 'startsAt' | 'endsAt'>) {
  const from = new Date(event.startsAt)
  const to = new Date(event.endsAt)
  return {
    date: `${from.getFullYear()}-${pad(from.getMonth() + 1)}-${pad(from.getDate())}`,
    start: `${pad(from.getHours())}:${pad(from.getMinutes())}`,
    end: `${pad(to.getHours())}:${pad(to.getMinutes())}`,
  }
}

/** "Sa 28.11.2026, 18:00–19:30" (Swiss style, browser time zone); `withDate: false` next to a date block. */
export function formatWhen(event: Pick<TeamEvent, 'startsAt' | 'endsAt'>, language: Language, withDate = true): string {
  return formatRange(event.startsAt, event.endsAt, language, withDate)
}

/**
 * The caller may answer until the event starts or its answer deadline passes (1.39.0), and not for a cancelled event
 * (the server decides; 409 otherwise).
 */
export const answerable = (event: Pick<TeamEvent, 'startsAt' | 'cancelled'> & { answersUntil?: string | null }, now = Date.now()) =>
  !event.cancelled && Date.parse(event.startsAt) > now && (!event.answersUntil || Date.parse(event.answersUntil) > now)

const attendancePath = (eventId: string, memberId: string) =>
  '/api/v1/events/' + encodeURIComponent(eventId) + '/attendance/' + encodeURIComponent(memberId)

export type AttendanceOutcome = 'ok' | 'closed' | 'denied'

async function attendanceWrite(path: string, method: 'PUT' | 'DELETE', csrfToken: string, body: object | undefined,
  request: typeof fetch): Promise<AttendanceOutcome> {
  const response = await request(path, {
    method, credentials: 'same-origin',
    headers: { 'X-CSRF-Token': csrfToken, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  })
  if (response.ok) return 'ok'
  if (response.status === 409) return 'closed'
  if (response.status === 401 || response.status === 403) return 'denied'
  throw new Error('Request failed')
}

/**
 * Answers for the member themselves or for one's child (OpenAPI 1.11.0). Without [note] a stored note stays; a note
 * (null or blank removes it) replaces it (1.39.0).
 */
export function answerAttendance(eventId: string, memberId: string, response: AttendanceResponse, csrfToken: string,
  request: typeof fetch = fetch, note?: string | null) {
  return attendanceWrite(attendancePath(eventId, memberId), 'PUT', csrfToken,
    note === undefined ? { response } : { response, note: note?.trim() || null }, request)
}

export function clearAttendance(eventId: string, memberId: string, csrfToken: string, request: typeof fetch = fetch) {
  return attendanceWrite(attendancePath(eventId, memberId), 'DELETE', csrfToken, undefined, request)
}

export type AttendanceList = { items: { displayName: string; response: AttendanceResponse | null; note: string | null }[]; counts: Counts }

/** Every team member's answer for one event, for the team's viewers and managers. */
export async function readAttendance(eventId: string, request: typeof fetch = fetch): Promise<AttendanceList | 'denied'> {
  const response = await request('/api/v1/events/' + encodeURIComponent(eventId) + '/attendance',
    { credentials: 'same-origin', cache: 'no-store' })
  if (response.status === 401 || response.status === 403) return 'denied'
  if (!response.ok) throw new Error('Attendance unavailable')
  const body: unknown = await response.json()
  if (!record(body) || Object.keys(body).length !== 2 || !Array.isArray(body.items) || !isCounts(body.counts) ||
    !body.items.every(item => record(item) && Object.keys(item).length === 3 && text(item.displayName) && isResponse(item.response) &&
      textOrNull(item.note))) {
    throw new Error('Invalid attendance')
  }
  return body as AttendanceList
}

export type AttendanceTally = { yes: number; no: number; maybe: number; noAnswer: number }
export type AttendanceStatistics = {
  from: string; to: string; held: number
  items: (AttendanceTally & { displayName: string })[]
  totals: AttendanceTally
}

const tally = (value: unknown, extra: string[] = []): boolean => record(value) &&
  Object.keys(value).length === 4 + extra.length && ['yes', 'no', 'maybe', 'noAnswer'].every(key => count(value[key]))

/** How each team member answered the team's past events (OpenAPI 1.18.0); dates are YYYY-MM-DD (UTC), both optional. */
export async function readAttendanceStatistics(teamId: string, from?: string, to?: string,
  request: typeof fetch = fetch): Promise<AttendanceStatistics | 'denied' | 'not-found' | 'invalid'> {
  const query = new URLSearchParams({ ...(from ? { from } : {}), ...(to ? { to } : {}) }).toString()
  const response = await request('/api/v1/teams/' + encodeURIComponent(teamId) + '/attendance-statistics' +
    (query ? '?' + query : ''), { credentials: 'same-origin', cache: 'no-store' })
  const refused = refusal(response.status)
  if (refused) return refused
  if (response.status === 400) return 'invalid'
  if (!response.ok) throw new Error('Statistics unavailable')
  const body: unknown = await response.json()
  if (!record(body) || Object.keys(body).length !== 5 || !text(body.from) || !text(body.to) || !count(body.held) ||
    !tally(body.totals) || !Array.isArray(body.items) ||
    !body.items.every(item => tally(item, ['displayName']) && text((item as Record<string, unknown>).displayName))) {
    throw new Error('Invalid statistics')
  }
  return body as AttendanceStatistics
}

/** A coach reminds the team members without an answer (OpenAPI 1.25.0). */
export type ReminderOutcome = { reminded: number } | 'closed' | 'email_off' | 'recent' | 'denied' | 'not-found'

export async function remindMissing(eventId: string, csrfToken: string, request: typeof fetch = fetch): Promise<ReminderOutcome> {
  const response = await request('/api/v1/events/' + encodeURIComponent(eventId) + '/attendance-reminders', {
    method: 'POST', credentials: 'same-origin', headers: { 'X-CSRF-Token': csrfToken },
  })
  const refused = refusal(response.status)
  if (refused) return refused
  if (response.status === 409) {
    const code = await response.json().then(value => (record(value) ? value.code : null), () => null)
    return code === 'email_off' || code === 'recent' ? code : 'closed'
  }
  if (!response.ok) throw new Error('Reminder failed')
  const body: unknown = await response.json()
  if (!record(body) || Object.keys(body).length !== 1 || typeof body.reminded !== 'number' || !Number.isInteger(body.reminded) || body.reminded < 0) {
    throw new Error('Invalid reminder answer')
  }
  return { reminded: body.reminded }
}

/**
 * "Yes to all" (OpenAPI 1.44.0): one answer for the listed events that have none yet; existing answers stay.
 * Answers how many were answered, or why not.
 */
export async function answerOpenEvents(memberId: string, eventIds: string[], response: AttendanceResponse, csrfToken: string,
  request: typeof fetch = fetch): Promise<{ answered: number } | 'denied' | 'failed'> {
  const result = await request('/api/v1/attendance/bulk', {
    method: 'POST', credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrfToken },
    body: JSON.stringify({ memberId, response, eventIds }),
  })
  if (result.status === 401 || result.status === 403) return 'denied'
  if (!result.ok) return 'failed'
  const body: unknown = await result.json().catch(() => null)
  const answered = (body as { answered?: unknown } | null)?.answered
  return typeof answered === 'number' ? { answered } : 'failed'
}

import type { Denied } from './api'

/**
 * GET /api/v1/members/{id}/details (OpenAPI 1.3.0). Only fields the caller may read are present:
 * an absent key means "not permitted", null means "readable and not set". Team managers receive only
 * id, names, email, phone and isPlayer; editors receive everything below.
 */
export type MemberDetails = {
  id: string
  firstName: string
  lastName: string
  dateOfBirth?: string | null
  email?: string | null
  phone?: string | null
  gender?: string | null
  isPlayer?: boolean
  archivedAt?: string | null
  hasLinkedLogin?: boolean
  /** Editors only (OpenAPI 1.15.0): whether the name is on the public member list. */
  listedPublicly?: boolean
  /** Editors only (OpenAPI 1.27.0): the J+S person number. */
  jsPersonNumber?: string | null
  invitation?: { status: 'NONE' | 'OPEN'; expiresAt?: string }
  /** A minor's team managers (OpenAPI 1.46.0): the guardians and how to reach them. */
  guardians?: Guardian[]
}
export type Guardian = { firstName: string; lastName: string; email: string | null; phone: string | null }

export function memberDetailsPath(memberId: string): string {
  return '/api/v1/members/' + encodeURIComponent(memberId) + '/details'
}

/** GET /api/v1/members/{id}/export (OpenAPI 1.7.0): the editor's JSON download, audited on the server. */
export function memberExportPath(memberId: string): string {
  return '/api/v1/members/' + encodeURIComponent(memberId) + '/export'
}

const optionalText = ['dateOfBirth', 'email', 'phone', 'gender', 'archivedAt', 'jsPersonNumber'] as const
const optionalFlag = ['isPlayer', 'hasLinkedLogin', 'listedPublicly'] as const
const known = new Set<string>(['id', 'firstName', 'lastName', 'invitation', 'guardians', ...optionalText, ...optionalFlag])
const guardianKeys = ['firstName', 'lastName', 'email', 'phone']

/** Validates the response shape strictly, so an unexpected field is never rendered. */
export function parseMemberDetails(value: unknown): MemberDetails {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Invalid details')
  const body = value as Record<string, unknown>
  if (Object.keys(body).some(key => !known.has(key))) throw new Error('Unexpected field')
  if (typeof body.id !== 'string' || typeof body.firstName !== 'string' || typeof body.lastName !== 'string') {
    throw new Error('Invalid details')
  }
  for (const key of optionalText) {
    if (key in body && body[key] !== null && typeof body[key] !== 'string') throw new Error('Invalid ' + key)
  }
  for (const key of optionalFlag) {
    if (key in body && typeof body[key] !== 'boolean') throw new Error('Invalid ' + key)
  }
  if ('invitation' in body) {
    const invitation = body.invitation as Record<string, unknown> | null
    if (!invitation || typeof invitation !== 'object' || (invitation.status !== 'NONE' && invitation.status !== 'OPEN') ||
        ('expiresAt' in invitation && typeof invitation.expiresAt !== 'string')) {
      throw new Error('Invalid invitation')
    }
  }
  if ('guardians' in body && (!Array.isArray(body.guardians) || body.guardians.length > 2 || !body.guardians.every(item => {
    const guardian = item as Record<string, unknown> | null
    return !!guardian && typeof guardian === 'object' && Object.keys(guardian).length === 4 &&
      guardianKeys.every(key => key in guardian) && typeof guardian.firstName === 'string' && typeof guardian.lastName === 'string' &&
      (guardian.email === null || typeof guardian.email === 'string') && (guardian.phone === null || typeof guardian.phone === 'string')
  }))) throw new Error('Invalid guardians')
  return body as MemberDetails
}

async function readDetails(memberId: string, signal: AbortSignal | undefined, request: typeof fetch) {
  const response = await request(memberDetailsPath(memberId),
    { credentials: 'same-origin', cache: 'no-store', ...(signal ? { signal } : {}) })
  if (response.status === 401 || response.status === 403) return 'denied' as const
  if (response.status === 404) return 'not-found' as const
  if (!response.ok) throw new Error('Details unavailable')
  return { details: parseMemberDetails(await response.json()), version: response.headers.get('ETag') }
}

/** 401/403 is 'denied' (also for members outside the caller's teams), 404 'not-found'; anything else throws. */
export async function fetchMemberDetails(memberId: string, signal?: AbortSignal,
  request: typeof fetch = fetch): Promise<MemberDetails | Denied | 'not-found'> {
  const read = await readDetails(memberId, signal, request)
  return typeof read === 'string' ? read : read.details
}

/** An editor's read for the edit form, with the version (ETag, OpenAPI 1.8.0) the replacement must send back. */
export async function fetchMemberForEdit(memberId: string, request: typeof fetch = fetch):
  Promise<{ details: MemberDetails; version: string } | Denied | 'not-found'> {
  const read = await readDetails(memberId, undefined, request)
  if (typeof read === 'string') return read
  if (!read.version) throw new Error('No version')
  return { details: read.details, version: read.version }
}

/** 'changed': the member was changed by someone else after it was read (412); read it again before saving. */
export type EditOutcome = 'ok' | Denied | 'invalid' | 'not-found' | 'conflict' | 'changed'

async function memberWrite(path: string, method: 'PUT' | 'POST', csrfToken: string, body: object | undefined,
  request: typeof fetch, ifMatch?: string): Promise<EditOutcome> {
  const response = await request(path, {
    method, credentials: 'same-origin',
    headers: { 'X-CSRF-Token': csrfToken, ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(ifMatch ? { 'If-Match': ifMatch } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  })
  if (response.ok) return 'ok'
  if (response.status === 401 || response.status === 403) return 'denied'
  if (response.status === 400) return 'invalid'
  if (response.status === 404) return 'not-found'
  if (response.status === 409) return 'conflict'
  if (response.status === 412) return 'changed'
  throw new Error('Request failed')
}

/**
 * PUT /api/v1/members/{id} (OpenAPI 1.4.0, conditional since 1.8.0) replaces every editable field: an omitted
 * contact or gender is cleared. Build the body only from a form filled from [fetchMemberForEdit], and send that
 * read's version, so a change made in between is refused ('changed') instead of overwritten.
 */
export function replaceMember(memberId: string, body: object, version: string, csrfToken: string,
  request: typeof fetch = fetch) {
  return memberWrite('/api/v1/members/' + encodeURIComponent(memberId), 'PUT', csrfToken, body, request, version)
}

/**
 * PUT /api/v1/members/{id}/public-listing (OpenAPI 1.15.0, EDIT_MEMBERS): show or hide a member's name on the public
 * list, at the version of the edit read. On success the new version is returned for the following replacement.
 */
export async function setMemberPublicListing(memberId: string, listed: boolean, version: string, csrfToken: string,
  request: typeof fetch = fetch): Promise<{ outcome: 'ok'; version: string } | { outcome: Exclude<EditOutcome, 'ok'> }> {
  const response = await request('/api/v1/members/' + encodeURIComponent(memberId) + '/public-listing', {
    method: 'PUT', credentials: 'same-origin',
    headers: { 'X-CSRF-Token': csrfToken, 'Content-Type': 'application/json', 'If-Match': version },
    body: JSON.stringify({ listedPublicly: listed }),
  })
  if (response.ok) {
    const next = response.headers.get('ETag')
    if (!next) throw new Error('No version')
    return { outcome: 'ok', version: next }
  }
  if (response.status === 401 || response.status === 403) return { outcome: 'denied' }
  if (response.status === 400) return { outcome: 'invalid' }
  if (response.status === 404) return { outcome: 'not-found' }
  if (response.status === 412) return { outcome: 'changed' }
  throw new Error('Request failed')
}

/**
 * PUT /api/v1/members/{id}/js-person-number (OpenAPI 1.27.0, EDIT_MEMBERS): set or clear the J+S person number, at the
 * version of the edit read; returns the new version.
 */
export async function setMemberJsNumber(memberId: string, number: string | null, version: string, csrfToken: string,
  request: typeof fetch = fetch): Promise<{ outcome: 'ok'; version: string } | { outcome: Exclude<EditOutcome, 'ok'> }> {
  const response = await request('/api/v1/members/' + encodeURIComponent(memberId) + '/js-person-number', {
    method: 'PUT', credentials: 'same-origin',
    headers: { 'X-CSRF-Token': csrfToken, 'Content-Type': 'application/json', 'If-Match': version },
    body: JSON.stringify({ jsPersonNumber: number }),
  })
  if (response.ok) {
    const next = response.headers.get('ETag')
    if (!next) throw new Error('No version')
    return { outcome: 'ok', version: next }
  }
  if (response.status === 401 || response.status === 403) return { outcome: 'denied' }
  if (response.status === 400) return { outcome: 'invalid' }
  if (response.status === 404) return { outcome: 'not-found' }
  if (response.status === 412) return { outcome: 'changed' }
  throw new Error('Request failed')
}

/** POST /api/v1/members/{id}/reactivate: 'conflict' means the record no longer fits the club's current policy. */
export function reactivateMember(memberId: string, csrfToken: string, request: typeof fetch = fetch) {
  return memberWrite('/api/v1/members/' + encodeURIComponent(memberId) + '/reactivate', 'POST', csrfToken, undefined, request)
}

/** The edit form's starting values; only an editor's full read has every field. */
export function draftFromDetails(details: MemberDetails) {
  if (!('dateOfBirth' in details) || typeof details.dateOfBirth !== 'string') throw new Error('Not a full read')
  return {
    firstName: details.firstName, lastName: details.lastName, dateOfBirth: details.dateOfBirth,
    email: details.email ?? '', phone: details.phone ?? '', isPlayer: details.isPlayer ?? false,
    gender: details.gender ?? '',
  }
}

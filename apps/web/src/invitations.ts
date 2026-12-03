import { sendJson, type Denied } from './api'

export type Invitation = { secret: string; expiresAt: string; emailed: boolean }
/** 1.45.0: send the link by email; the children the invitee becomes guardian of on acceptance. */
export type InvitationOptions = { sendEmail: boolean; guardianOf: string[] }
/** Why an invitation was refused (409): open or linked already; a ticked child cannot get this guardian; no email. */
export type InvitationRefusal = 'conflict' | 'guardian' | 'no_email' | 'email_off'

export function invitationPath(memberId: string): string {
  return '/api/v1/members/' + encodeURIComponent(memberId) + '/invitation'
}

export function accountLinkPath(memberId: string): string {
  return '/api/v1/members/' + encodeURIComponent(memberId) + '/account-link'
}

/** The link an administrator hands over. The secret travels in the fragment, so it is never sent to a server. */
export function invitationLink(origin: string, secret: string): string {
  return origin + '/#invite=' + secret
}

/** Reads a secret from a location hash such as "#invite=abc"; anything else is null. */
export function secretFromHash(hash: string): string | null {
  const match = /^#invite=([A-Za-z0-9_-]{43})$/.exec(hash)
  return match ? match[1]! : null
}

/** Creates an invitation, with [options] (1.45.0) sent as the body. */
export async function createInvitation(memberId: string, csrfToken: string,
  request: typeof fetch = fetch, options?: InvitationOptions): Promise<Invitation | Denied | InvitationRefusal> {
  const response = await request(invitationPath(memberId), {
    method: 'POST', credentials: 'same-origin',
    headers: options ? { 'X-CSRF-Token': csrfToken, 'Content-Type': 'application/json' } : { 'X-CSRF-Token': csrfToken },
    body: options ? JSON.stringify(options) : undefined,
  })
  if (response.status === 401 || response.status === 403) return 'denied'
  if (response.status === 409) {
    const code: unknown = await response.json().then(value => (value as { code?: unknown } | null)?.code, () => null)
    return code === 'guardian' || code === 'no_email' || code === 'email_off' ? code : 'conflict'
  }
  if (!response.ok) throw new Error('Invitation failed')
  const value: unknown = await response.json()
  if (!value || typeof value !== 'object' || !('secret' in value) || typeof value.secret !== 'string' ||
      !('expiresAt' in value) || typeof value.expiresAt !== 'string' || !secretFromHash('#invite=' + value.secret) ||
      !('emailed' in value) || typeof value.emailed !== 'boolean') {
    throw new Error('Invalid invitation')
  }
  return { secret: value.secret, expiresAt: value.expiresAt, emailed: value.emailed }
}

export type BulkInvitations = { sent: number; alreadyInvited: number; withoutEmail: number }

/** Invites by email everyone who can be invited (1.45.0); 'email_off' when the club sends no email. */
export async function inviteEveryone(csrfToken: string, request: typeof fetch = fetch): Promise<BulkInvitations | Denied | 'email_off'> {
  const response = await request('/api/v1/invitations/bulk', {
    method: 'POST', credentials: 'same-origin', headers: { 'X-CSRF-Token': csrfToken },
  })
  if (response.status === 401 || response.status === 403) return 'denied'
  if (response.status === 409) return 'email_off'
  if (!response.ok) throw new Error('Invitations failed')
  const value: unknown = await response.json()
  const counts = value as Record<string, unknown> | null
  if (!counts || !(['sent', 'alreadyInvited', 'withoutEmail'] as const).every(key => typeof counts[key] === 'number')) {
    throw new Error('Invalid answer')
  }
  return counts as BulkInvitations
}

async function remove(path: string, csrfToken: string, request: typeof fetch): Promise<'ok' | Denied | 'conflict'> {
  const outcome = await sendJson(path, 'DELETE', csrfToken, undefined, request)
  if (outcome === 'unauthenticated' || outcome === 'forbidden') return 'denied'
  if (outcome === 'conflict') return 'conflict'
  if (outcome !== 'ok') throw new Error('Request rejected')
  return 'ok'
}

export const revokeInvitation = (memberId: string, csrfToken: string, request: typeof fetch = fetch) =>
  remove(invitationPath(memberId), csrfToken, request)

export const unlinkAccount = (memberId: string, csrfToken: string, request: typeof fetch = fetch) =>
  remove(accountLinkPath(memberId), csrfToken, request)

export type AcceptOutcome = 'ok' | 'invalid' | 'rate-limited' | 'unavailable'

/** Accepts an invitation for the signed-in account. Every refusal is one generic 'invalid'. */
export async function acceptInvitation(secret: string, csrfToken: string,
  request: typeof fetch = fetch): Promise<AcceptOutcome> {
  const response = await request('/api/v1/invitations/accept', {
    method: 'POST', credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrfToken },
    body: JSON.stringify({ secret }),
  })
  if (response.ok) return 'ok'
  if (response.status === 429) return 'rate-limited'
  if (response.status === 400 || response.status === 401 || response.status === 403) return 'invalid'
  return 'unavailable'
}

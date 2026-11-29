import { refusal, type Denied } from './api'

/** An email given up after every attempt (OpenAPI 1.43.0), for EDIT_MEMBERS holders. */
export type EmailFailure = { id: string; memberId: string; firstName: string; lastName: string; subject: string; failedAt: string }

const fields = ['id', 'memberId', 'firstName', 'lastName', 'subject', 'failedAt'] as const
const isFailure = (value: unknown): value is EmailFailure =>
  typeof value === 'object' && value !== null && fields.every(key => typeof (value as Record<string, unknown>)[key] === 'string')

export async function readEmailFailures(request: typeof fetch = fetch): Promise<EmailFailure[] | Denied> {
  const response = await request('/api/v1/email-failures', { credentials: 'same-origin', cache: 'no-store' })
  if (refusal(response.status) === 'denied') return 'denied'
  if (!response.ok) throw new Error('Request failed')
  const items = ((await response.json()) as { items?: unknown } | null)?.items
  if (!Array.isArray(items) || !items.every(isFailure)) throw new Error('Invalid response')
  return items
}

/** Removes one from the list; a 404 means someone dismissed it already, which is the same result. */
export async function dismissEmailFailure(id: string, csrfToken: string, request: typeof fetch = fetch): Promise<'ok' | 'failed'> {
  const response = await request(`/api/v1/email-failures/${encodeURIComponent(id)}`, {
    method: 'DELETE', credentials: 'same-origin', headers: { 'X-CSRF-Token': csrfToken },
  })
  return response.ok || refusal(response.status) === 'not-found' ? 'ok' : 'failed'
}

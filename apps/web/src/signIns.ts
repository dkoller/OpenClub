import { refusal, sendJson, type Denied } from './api'
import type { Language } from './language'

/** One of the caller's sign-ins (OpenAPI 1.43.0, ADR-0008 addendum 47). */
export type SignIn = { id: string; current: boolean; device: string | null; signedInAt: string; lastUsedAt: string; endsAt: string }

const read = { credentials: 'same-origin', cache: 'no-store' } as const
const isSignIn = (value: unknown): value is SignIn => {
  if (typeof value !== 'object' || value === null) return false
  const item = value as Record<string, unknown>
  return typeof item.id === 'string' && typeof item.current === 'boolean' &&
    (item.device === null || typeof item.device === 'string') && typeof item.signedInAt === 'string' &&
    typeof item.lastUsedAt === 'string' && typeof item.endsAt === 'string'
}

/** The caller's valid sign-ins, this device first. */
export async function readSignIns(request: typeof fetch = fetch): Promise<SignIn[] | Denied> {
  const response = await request('/api/v1/me/sessions', read)
  if (refusal(response.status) === 'denied') return 'denied'
  if (!response.ok) throw new Error('Request failed')
  const body: unknown = await response.json()
  const items = (body as { items?: unknown } | null)?.items
  if (!Array.isArray(items) || !items.every(isSignIn)) throw new Error('Invalid response')
  return items
}

/** 'gone': that sign-in has ended already. */
export async function endSignIn(id: string, csrfToken: string, request: typeof fetch = fetch): Promise<'ok' | 'gone' | 'failed'> {
  const response = await request(`/api/v1/me/sessions/${encodeURIComponent(id)}`, {
    method: 'DELETE', credentials: 'same-origin', headers: { 'X-CSRF-Token': csrfToken },
  })
  if (response.ok) return 'ok'
  return refusal(response.status) === 'not-found' ? 'gone' : 'failed'
}

export async function endOtherSignIns(csrfToken: string, request: typeof fetch = fetch): Promise<'ok' | 'failed'> {
  return await sendJson('/api/v1/me/sessions/sign-out-others', 'POST', csrfToken, undefined, request) === 'ok' ? 'ok' : 'failed'
}

const on = { de: ' auf ', en: ' on ', fr: ' sur ', it: ' su ' } as const

/** The server's rough device name ("Firefox on Windows") in the page's language. */
export const deviceName = (device: string, language: Language) => device.replace(' on ', on[language])

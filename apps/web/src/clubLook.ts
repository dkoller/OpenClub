import { refusal } from './api'

/**
 * Club colour and logo (OpenAPI 1.48.0, decision 104). The colour is the main colour of buttons and highlights, which
 * carry white text, so white on it must reach 4.5:1 (WCAG AA) — the server checks the same.
 */
export const DEFAULT_COLOUR = '#0e5c63'
export const MAX_LOGO_BYTES = 200 * 1024

function channel(hex: string, index: number) {
  const value = parseInt(hex.slice(index, index + 2), 16) / 255
  return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
}

/** WCAG contrast of white text on #rrggbb. */
export function contrastWithWhite(hex: string): number {
  const luminance = 0.2126 * channel(hex, 1) + 0.7152 * channel(hex, 3) + 0.0722 * channel(hex, 5)
  return 1.05 / (luminance + 0.05)
}

export const readable = (hex: string) => /^#[0-9a-f]{6}$/.test(hex) && contrastWithWhite(hex) >= 4.5

/** Mixes #rrggbb with white (amount > 0) or black (amount < 0). */
function mix(hex: string, amount: number) {
  const target = amount > 0 ? 255 : 0
  const part = (index: number) => {
    const value = parseInt(hex.slice(index, index + 2), 16)
    return Math.round(value + (target - value) * Math.abs(amount)).toString(16).padStart(2, '0')
  }
  return `#${part(1)}${part(3)}${part(5)}`
}

/** The three colours the stylesheet uses, from the club's main colour. */
export function palette(hex: string) {
  return { club: hex, clubDark: mix(hex, -0.28), clubSoft: mix(hex, 0.88) }
}

/** Sets the club's colours on the page, or back to the stylesheet's default with null. */
export function applyColour(hex: string | null, root: HTMLElement = document.documentElement) {
  if (!hex || !readable(hex)) {
    for (const name of ['--club', '--club-dark', '--club-soft']) root.style.removeProperty(name)
    return
  }
  const colours = palette(hex)
  root.style.setProperty('--club', colours.club)
  root.style.setProperty('--club-dark', colours.clubDark)
  root.style.setProperty('--club-soft', colours.clubSoft)
}

export type LookOutcome = 'ok' | 'invalid' | 'denied' | 'failed'

async function send(path: string, init: RequestInit, csrfToken: string, request: typeof fetch = fetch): Promise<LookOutcome> {
  const response = await request(path, { ...init, credentials: 'same-origin',
    headers: { ...(init.headers as Record<string, string> | undefined), 'X-CSRF-Token': csrfToken } })
  if (response.status === 204) return 'ok'
  if (response.status === 400) return 'invalid'
  return refusal(response.status) === 'denied' ? 'denied' : 'failed'
}

export type ColourInput = { brandColor: string | null }

export const setColour = (hex: string | null, csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/brand-color', { method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ brandColor: hex } satisfies ColourInput) }, csrfToken, request)

/** The picture itself as the body, with its own type (PNG or JPEG, checked by the server too). */
export const uploadLogo = (file: Blob, csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/logo', { method: 'PUT', headers: { 'Content-Type': file.type }, body: file }, csrfToken, request)

export const removeLogo = (csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/logo', { method: 'DELETE' }, csrfToken, request)

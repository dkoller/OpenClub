import { refusal } from './api'

/**
 * Club colour and logo (OpenAPI 1.48.0, decision 104; accent since 1.49.0; heading style and button shape since 1.50.0). The primary colour is for buttons and
 * navigation, which carry white text, so white on it must reach 4.5:1 (WCAG AA) — the server checks the same.
 * The accent colour is for highlights, active states and badges; it has no white-text constraint because the app
 * auto-detects whether to use black or white text on it.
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

/** The three shades the stylesheet uses for the primary club colour. */
export function palette(hex: string) {
  return { club: hex, clubDark: mix(hex, -0.28), clubSoft: mix(hex, 0.88) }
}

/** The four accent values: the colour itself, a darker and lighter shade, and black or white text on it. */
export function accentPalette(hex: string) {
  return { accent: hex, accentDark: mix(hex, -0.28), accentSoft: mix(hex, 0.88),
    accentText: contrastWithWhite(hex) >= 4.5 ? '#ffffff' : '#000000' }
}

/** Sets the club's colours on the page, or back to the stylesheet's default with null. */
export function applyColour(brand: string | null, accent: string | null = null, root: HTMLElement = document.documentElement) {
  if (!brand || !readable(brand)) {
    for (const name of ['--club', '--club-dark', '--club-soft']) root.style.removeProperty(name)
  } else {
    const colours = palette(brand)
    root.style.setProperty('--club', colours.club)
    root.style.setProperty('--club-dark', colours.clubDark)
    root.style.setProperty('--club-soft', colours.clubSoft)
  }
  if (!accent || !/^#[0-9a-f]{6}$/.test(accent)) {
    for (const name of ['--accent', '--accent-dark', '--accent-soft', '--accent-text']) root.style.removeProperty(name)
  } else {
    const colours = accentPalette(accent)
    root.style.setProperty('--accent', colours.accent)
    root.style.setProperty('--accent-dark', colours.accentDark)
    root.style.setProperty('--accent-soft', colours.accentSoft)
    root.style.setProperty('--accent-text', colours.accentText)
  }
}

/** How headings and buttons look (OpenAPI 1.50.0, decision 106): the app's own, or slab-serif headings and fully rounded buttons. */
export type HeadingStyle = 'standard' | 'slab'
export type ButtonShape = 'standard' | 'pill'
export const HEADING_STYLES: readonly HeadingStyle[] = ['standard', 'slab']
export const BUTTON_SHAPES: readonly ButtonShape[] = ['standard', 'pill']

/** Sets the club's style on the page for the stylesheet to read; "standard" removes it. */
export function applyStyle(heading: HeadingStyle, button: ButtonShape, root: HTMLElement = document.documentElement) {
  if (heading === 'standard') delete root.dataset.heading; else root.dataset.heading = heading
  if (button === 'standard') delete root.dataset.button; else root.dataset.button = button
}

export type LookOutcome = 'ok' | 'invalid' | 'denied' | 'failed'

async function send(path: string, init: RequestInit, csrfToken: string, request: typeof fetch = fetch): Promise<LookOutcome> {
  const response = await request(path, { ...init, credentials: 'same-origin',
    headers: { ...(init.headers as Record<string, string> | undefined), 'X-CSRF-Token': csrfToken } })
  if (response.status === 204) return 'ok'
  if (response.status === 400) return 'invalid'
  return refusal(response.status) === 'denied' ? 'denied' : 'failed'
}

export type LookInput = { brandColor: string | null; accentColor: string | null; headingStyle: HeadingStyle; buttonShape: ButtonShape }

/** Colours and style in one write (the server keeps what is left out; this page always sends all four). */
export const setLook = (look: LookInput, csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/brand-color', { method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(look) }, csrfToken, request)

/** The picture itself as the body, with its own type (PNG or JPEG, checked by the server too). */
export const uploadLogo = (file: Blob, csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/logo', { method: 'PUT', headers: { 'Content-Type': file.type }, body: file }, csrfToken, request)

export const removeLogo = (csrfToken: string, request: typeof fetch = fetch) =>
  send('/api/v1/club/logo', { method: 'DELETE' }, csrfToken, request)

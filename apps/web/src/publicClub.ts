/** What everyone may know about the club (OpenAPI 1.35.0, colour and logo since 1.48.0, accent since 1.49.0). */
export type PublicClub = { name: string; brandColor: string | null; accentColor: string | null; logoVersion: number | null }

/**
 * The club's name, colours and logo version for everyone, sent without credentials. Null when there is no club yet or
 * the answer is anything but exactly those four fields.
 */
export async function readPublicClub(request: typeof fetch = fetch): Promise<PublicClub | null> {
  const response = await request('/api/v1/public/club', { credentials: 'omit', cache: 'no-store' })
  if (!response.ok) return null
  const value: unknown = await response.json()
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null
  const keys = Object.keys(value).sort().join(',')
  if (keys !== 'accentColor,brandColor,logoVersion,name') return null
  const { name, brandColor, accentColor, logoVersion } = value as Record<string, unknown>
  if (typeof name !== 'string' || name.trim() === '') return null
  if (brandColor !== null && !(typeof brandColor === 'string' && /^#[0-9a-f]{6}$/.test(brandColor))) return null
  if (accentColor !== null && !(typeof accentColor === 'string' && /^#[0-9a-f]{6}$/.test(accentColor))) return null
  if (logoVersion !== null && !(typeof logoVersion === 'number' && Number.isInteger(logoVersion) && logoVersion > 0)) return null
  return { name, brandColor, accentColor, logoVersion }
}

/** The logo's address; the version makes a browser fetch a new logo at once. */
export const logoUrl = (version: number) => `/api/v1/public/club/logo?v=${version}`

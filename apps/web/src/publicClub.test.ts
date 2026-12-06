import { describe, expect, it, vi } from 'vitest'
import { logoUrl, readPublicClub } from './publicClub'

const res = (status: number, body?: unknown) =>
  ({ ok: status >= 200 && status < 300, status, json: async () => body }) as Response

const club = { name: 'X', brandColor: null, accentColor: null, headingStyle: 'standard', buttonShape: 'standard', logoVersion: null }

describe('readPublicClub', () => {
  it('reads the name, colours, style and logo version, without credentials', async () => {
    const full = { name: 'FC Musterfeld', brandColor: '#8b0000', accentColor: '#fbd314', headingStyle: 'slab', buttonShape: 'pill', logoVersion: 3 }
    const request = vi.fn().mockResolvedValue(res(200, full))
    expect(await readPublicClub(request)).toEqual(full)
    expect(request).toHaveBeenCalledWith('/api/v1/public/club', { credentials: 'omit', cache: 'no-store' })
    expect(await readPublicClub(vi.fn().mockResolvedValue(res(200, club)))).toEqual(club)
  })

  it('is null without a club or for any other answer', async () => {
    const { logoVersion: _logo, ...withoutLogo } = club
    const { headingStyle: _heading, ...withoutStyle } = club
    for (const answer of [res(404, { code: 'not_found' }), res(503), res(200, { name: 'X' }),
      res(200, { ...club, id: 'y' }), res(200, { ...club, name: '' }),
      res(200, { ...club, brandColor: 'red' }), res(200, { ...club, accentColor: 'red' }),
      res(200, { ...club, headingStyle: 'serif' }), res(200, { ...club, headingStyle: null }),
      res(200, { ...club, buttonShape: 'slab' }), res(200, { ...club, buttonShape: 'Pill' }),
      res(200, withoutStyle), res(200, { ...club, logoVersion: 0 }), res(200, ['x']), res(200, withoutLogo)]) {
      expect(await readPublicClub(vi.fn().mockResolvedValue(answer))).toBeNull()
    }
  })

  it('versions the logo address', () => {
    expect(logoUrl(7)).toBe('/api/v1/public/club/logo?v=7')
  })
})

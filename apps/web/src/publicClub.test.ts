import { describe, expect, it, vi } from 'vitest'
import { logoUrl, readPublicClub } from './publicClub'

const res = (status: number, body?: unknown) =>
  ({ ok: status >= 200 && status < 300, status, json: async () => body }) as Response

describe('readPublicClub', () => {
  it('reads the name, colours and logo version, without credentials', async () => {
    const request = vi.fn().mockResolvedValue(res(200, { name: 'FC Musterfeld', brandColor: '#8b0000', accentColor: '#fbd314', logoVersion: 3 }))
    expect(await readPublicClub(request)).toEqual({ name: 'FC Musterfeld', brandColor: '#8b0000', accentColor: '#fbd314', logoVersion: 3 })
    expect(request).toHaveBeenCalledWith('/api/v1/public/club', { credentials: 'omit', cache: 'no-store' })
    expect(await readPublicClub(vi.fn().mockResolvedValue(res(200, { name: 'X', brandColor: null, accentColor: null, logoVersion: null }))))
      .toEqual({ name: 'X', brandColor: null, accentColor: null, logoVersion: null })
  })

  it('is null without a club or for any other answer', async () => {
    for (const answer of [res(404, { code: 'not_found' }), res(503), res(200, { name: 'X' }),
      res(200, { name: 'X', brandColor: null, accentColor: null, logoVersion: null, id: 'y' }),
      res(200, { name: '', brandColor: null, accentColor: null, logoVersion: null }),
      res(200, { name: 'X', brandColor: 'red', accentColor: null, logoVersion: null }),
      res(200, { name: 'X', brandColor: null, accentColor: 'red', logoVersion: null }),
      res(200, { name: 'X', brandColor: null, accentColor: null, logoVersion: 0 }), res(200, ['x']),
      res(200, { name: 'X', brandColor: null, logoVersion: null })]) {
      expect(await readPublicClub(vi.fn().mockResolvedValue(answer))).toBeNull()
    }
  })

  it('versions the logo address', () => {
    expect(logoUrl(7)).toBe('/api/v1/public/club/logo?v=7')
  })
})

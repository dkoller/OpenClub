import { describe, expect, it, vi } from 'vitest'
import { acceptInvitation, accountLinkPath, createInvitation, invitationLink, invitationPath, inviteEveryone, revokeInvitation,
  secretFromHash, unlinkAccount } from './invitations'

const csrf = 'x'.repeat(43)
const secret = 'A'.repeat(43)
const res = (status: number, body?: unknown) => ({ ok: status >= 200 && status < 300, status, json: async () => body })

describe('invitation requests', () => {
  it('encodes member ids and keeps the secret in the fragment', () => {
    expect(invitationPath('a/b')).toBe('/api/v1/members/a%2Fb/invitation')
    expect(accountLinkPath('a/b')).toBe('/api/v1/members/a%2Fb/account-link')
    expect(invitationLink('https://club.example', secret)).toBe('https://club.example/#invite=' + secret)
  })

  it('only reads a well formed secret from the hash', () => {
    expect(secretFromHash('#invite=' + secret)).toBe(secret)
    for (const bad of ['', '#invite=', '#invite=short', '#other=' + secret, '#invite=' + secret + 'x', '#invite=' + '!'.repeat(43)]) {
      expect(secretFromHash(bad)).toBeNull()
    }
  })

  it('creates an invitation with CSRF and maps outcomes', async () => {
    const ok = vi.fn().mockResolvedValue(res(201, { secret, expiresAt: '2026-01-01T00:00:00Z', emailed: false }))
    expect(await createInvitation('m1', csrf, ok)).toEqual({ secret, expiresAt: '2026-01-01T00:00:00Z', emailed: false })
    expect(ok.mock.calls[0][1]).toMatchObject({ method: 'POST', headers: { 'X-CSRF-Token': csrf }, body: undefined })
    const mailed = vi.fn().mockResolvedValue(res(201, { secret, expiresAt: '2026-01-01T00:00:00Z', emailed: true }))
    expect(await createInvitation('m1', csrf, mailed, { sendEmail: true, guardianOf: ['k1'] })).toMatchObject({ emailed: true })
    expect(mailed.mock.calls[0][1]).toMatchObject({ headers: { 'X-CSRF-Token': csrf, 'Content-Type': 'application/json' },
      body: '{"sendEmail":true,"guardianOf":["k1"]}' })
    for (const code of ['guardian', 'no_email', 'email_off'] as const) {
      expect(await createInvitation('m1', csrf, vi.fn().mockResolvedValue(res(409, { code })))).toBe(code)
    }
    expect(await createInvitation('m1', csrf, vi.fn().mockResolvedValue(res(403)))).toBe('denied')
    expect(await createInvitation('m1', csrf, vi.fn().mockResolvedValue(res(401)))).toBe('denied')
    expect(await createInvitation('m1', csrf, vi.fn().mockResolvedValue(res(409)))).toBe('conflict')
    for (const bad of [res(503), res(201, {}), res(201, null), res(201, { secret: 'short', expiresAt: 'x', emailed: false }),
      res(201, { secret, expiresAt: '2026-01-01T00:00:00Z' })]) {
      await expect(createInvitation('m1', csrf, vi.fn().mockResolvedValue(bad))).rejects.toThrow()
    }
  })

  it('invites everyone by email and reads the counts strictly', async () => {
    const ok = vi.fn().mockResolvedValue(res(200, { sent: 3, alreadyInvited: 1, withoutEmail: 0 }))
    expect(await inviteEveryone(csrf, ok)).toEqual({ sent: 3, alreadyInvited: 1, withoutEmail: 0 })
    expect(ok.mock.calls[0]).toEqual(['/api/v1/invitations/bulk', expect.objectContaining({ method: 'POST', headers: { 'X-CSRF-Token': csrf } })])
    expect(await inviteEveryone(csrf, vi.fn().mockResolvedValue(res(409, { code: 'email_off' })))).toBe('email_off')
    expect(await inviteEveryone(csrf, vi.fn().mockResolvedValue(res(403)))).toBe('denied')
    await expect(inviteEveryone(csrf, vi.fn().mockResolvedValue(res(200, { sent: 1 })))).rejects.toThrow()
  })

  it('revokes and unlinks with CSRF and maps outcomes', async () => {
    const ok = vi.fn().mockResolvedValue(res(204))
    expect(await revokeInvitation('m1', csrf, ok)).toBe('ok')
    const deleted = expect.objectContaining({ method: 'DELETE', headers: expect.objectContaining({ 'X-CSRF-Token': csrf }) })
    expect(ok.mock.calls[0]).toEqual(['/api/v1/members/m1/invitation', deleted])
    expect(await unlinkAccount('m1', csrf, ok)).toBe('ok')
    expect(ok.mock.calls[1]).toEqual(['/api/v1/members/m1/account-link', deleted])
    expect(await unlinkAccount('m1', csrf, vi.fn().mockResolvedValue(res(403)))).toBe('denied')
    expect(await unlinkAccount('m1', csrf, vi.fn().mockResolvedValue(res(409)))).toBe('conflict')
    await expect(unlinkAccount('m1', csrf, vi.fn().mockResolvedValue(res(503)))).rejects.toThrow()
  })

  it('accepts with the secret in the body and maps every failure generically', async () => {
    const ok = vi.fn().mockResolvedValue(res(204))
    expect(await acceptInvitation(secret, csrf, ok)).toBe('ok')
    expect(ok.mock.calls[0][0]).toBe('/api/v1/invitations/accept')
    expect(ok.mock.calls[0][1]).toMatchObject({ method: 'POST', body: JSON.stringify({ secret }), headers: { 'X-CSRF-Token': csrf } })
    for (const status of [400, 401, 403]) {
      expect(await acceptInvitation(secret, csrf, vi.fn().mockResolvedValue(res(status)))).toBe('invalid')
    }
    expect(await acceptInvitation(secret, csrf, vi.fn().mockResolvedValue(res(429)))).toBe('rate-limited')
    expect(await acceptInvitation(secret, csrf, vi.fn().mockResolvedValue(res(503)))).toBe('unavailable')
  })
})

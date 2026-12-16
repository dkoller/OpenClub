import { describe, expect, it, vi } from 'vitest'
import { deviceName, endOtherSignIns, endSignIn, readSignIns } from './signIns'
import { dismissEmailFailure, readEmailFailures } from './emailFailures'

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
const signIn = { id: 's1', current: true, device: 'Firefox on Windows', signedInAt: '2026-11-29T08:00:00Z', lastUsedAt: '2026-11-29T09:00:00Z', endsAt: '2026-12-13T09:00:00Z' }
const failure = { id: 'f1', memberId: 'm1', firstName: 'Lea', lastName: 'Muster', subject: 'Training', failedAt: '2026-11-29T08:00:00Z' }

describe('sign-ins', () => {
  it('reads the list uncached and refuses a malformed body', async () => {
    const request = vi.fn().mockResolvedValue(json({ items: [signIn] }))
    expect(await readSignIns(request)).toEqual([signIn])
    expect(request).toHaveBeenCalledWith('/api/v1/me/sessions', { credentials: 'same-origin', cache: 'no-store' })
    expect(await readSignIns(vi.fn().mockResolvedValue(json({}, 401)))).toBe('denied')
    await expect(readSignIns(vi.fn().mockResolvedValue(json({ items: [{ id: 's1' }] })))).rejects.toThrow()
  })
  it('ends one sign-in or all others with the CSRF token', async () => {
    const request = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))
    expect(await endSignIn('s 2', 'token', request)).toBe('ok')
    expect(request).toHaveBeenCalledWith('/api/v1/me/sessions/s%202', expect.objectContaining({ method: 'DELETE', headers: { 'X-CSRF-Token': 'token' } }))
    expect(await endSignIn('s2', 'token', vi.fn().mockResolvedValue(json({}, 404)))).toBe('gone')
    expect(await endSignIn('s2', 'token', vi.fn().mockResolvedValue(json({}, 403)))).toBe('failed')
    const others = vi.fn().mockResolvedValue(json({ ended: 2 }))
    expect(await endOtherSignIns('token', others)).toBe('ok')
    expect(others).toHaveBeenCalledWith('/api/v1/me/sessions/sign-out-others',
      expect.objectContaining({ method: 'POST', headers: expect.objectContaining({ 'X-CSRF-Token': 'token' }) }))
    expect(await endOtherSignIns('token', vi.fn().mockResolvedValue(json({}, 403)))).toBe('failed')
  })
  it('names the device in the page language', () => {
    expect(deviceName('Firefox on Windows', 'de')).toBe('Firefox auf Windows')
    expect(deviceName('Safari on iPhone', 'fr')).toBe('Safari sur iPhone')
    expect(deviceName('Chrome', 'it')).toBe('Chrome')
  })
})

describe('undelivered emails', () => {
  it('reads the list, denied for others', async () => {
    expect(await readEmailFailures(vi.fn().mockResolvedValue(json({ items: [failure] })))).toEqual([failure])
    expect(await readEmailFailures(vi.fn().mockResolvedValue(json({}, 403)))).toBe('denied')
    await expect(readEmailFailures(vi.fn().mockResolvedValue(json({ items: [{ id: 'f1' }] })))).rejects.toThrow()
  })
  it('dismisses; one dismissed already counts as done', async () => {
    expect(await dismissEmailFailure('f1', 't', vi.fn().mockResolvedValue(new Response(null, { status: 204 })))).toBe('ok')
    expect(await dismissEmailFailure('f1', 't', vi.fn().mockResolvedValue(json({}, 404)))).toBe('ok')
    expect(await dismissEmailFailure('f1', 't', vi.fn().mockResolvedValue(json({}, 403)))).toBe('failed')
  })
})

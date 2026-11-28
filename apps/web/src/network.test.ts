import { describe, expect, it, vi } from 'vitest'
import { SIGNED_OUT, newerVersion, watchedFetch } from './network'

const res = (status: number, body: unknown = {}) => new Response(JSON.stringify(body), { status })

describe('network', () => {
  it('tells the app once when an API call finds the session ended', async () => {
    const events = new EventTarget()
    const heard = vi.fn()
    events.addEventListener(SIGNED_OUT, heard)
    const request = watchedFetch(vi.fn().mockImplementation(() => Promise.resolve(res(401))), events)
    await request('/api/v1/me/events')
    await request('/api/v1/teams')
    expect(heard).toHaveBeenCalledTimes(1)
    // The sign-in check itself and the public reads answer 401 by design.
    await watchedFetch(vi.fn().mockResolvedValue(res(401)), events)('/api/v1/session')
    expect(heard).toHaveBeenCalledTimes(1)
  })

  it('gives up after the timeout and honours the caller’s own cancel', async () => {
    const hanging = vi.fn().mockImplementation((_: unknown, init: RequestInit) => new Promise((_resolve, reject) => {
      init.signal?.addEventListener('abort', () => reject(init.signal?.reason))
    }))
    await expect(watchedFetch(hanging, new EventTarget(), 20)('/api/v1/teams')).rejects.toMatchObject({ name: 'TimeoutError' })
    const own = new AbortController()
    const pending = watchedFetch(hanging, new EventTarget(), 10_000)('/api/v1/teams', { signal: own.signal })
    own.abort(new DOMException('left the page', 'AbortError'))
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' })
  })

  it('passes other requests through untouched', async () => {
    const original = vi.fn().mockResolvedValue(res(401))
    await watchedFetch(original, new EventTarget())('/version.json', { cache: 'no-store' })
    expect(original).toHaveBeenCalledWith('/version.json', { cache: 'no-store' })
  })

  it('sees a newer deployed build', async () => {
    expect(await newerVersion('a', vi.fn().mockResolvedValue(res(200, { build: 'b' })))).toBe(true)
    expect(await newerVersion('a', vi.fn().mockResolvedValue(res(200, { build: 'a' })))).toBe(false)
    expect(await newerVersion('a', vi.fn().mockResolvedValue(res(404)))).toBe(false)
    expect(await newerVersion('a', vi.fn().mockRejectedValue(new Error('offline')))).toBe(false)
  })
})

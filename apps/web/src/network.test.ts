import { describe, expect, it, vi } from 'vitest'
import { SIGNED_OUT, newerVersion, watchedFetch, UPDATE_AVAILABLE, watchVersion } from './network'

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
    for (const path of ['/api/v1/public/club', '/api/v1/join-requests', '/api/v1/calendar/feed.ics']) {
      await watchedFetch(vi.fn().mockResolvedValue(res(401)), events)(path)
    }
    expect(heard).toHaveBeenCalledTimes(1)
  })

  it('tells the app again after a successful answer', async () => {
    const events = new EventTarget()
    const heard = vi.fn()
    events.addEventListener(SIGNED_OUT, heard)
    let status = 401
    const request = watchedFetch(vi.fn().mockImplementation(() => Promise.resolve(res(status))), events)
    await request('/api/v1/teams')
    status = 200
    await request('/api/v1/teams')
    status = 401
    await request('/api/v1/teams')
    expect(heard).toHaveBeenCalledTimes(2)
  })

  it('tells the app again only after a successful answer, not after a refusal or a server error', async () => {
    const events = new EventTarget()
    const heard = vi.fn()
    events.addEventListener(SIGNED_OUT, heard)
    let status = 401
    const request = watchedFetch(vi.fn().mockImplementation(() => Promise.resolve(res(status))), events)
    await request('/api/v1/teams')
    for (const between of [403, 500]) {
      status = between
      await request('/api/v1/teams')
      status = 401
      await request('/api/v1/teams')
    }
    expect(heard).toHaveBeenCalledTimes(1)
  })

  it('gives up at once when the caller cancelled before the request started', async () => {
    const hanging = vi.fn().mockImplementation((_: unknown, init: RequestInit) => new Promise((_resolve, reject) => {
      if (init.signal?.aborted) reject(init.signal.reason)
      init.signal?.addEventListener('abort', () => reject(init.signal?.reason))
    }))
    const own = new AbortController()
    own.abort(new DOMException('left the page', 'AbortError'))
    await expect(watchedFetch(hanging, new EventTarget(), 1_000)('/api/v1/teams', { signal: own.signal }))
      .rejects.toMatchObject({ name: 'AbortError' })
  })

  it('gives up after 30 seconds by default', async () => {
    vi.useFakeTimers()
    try {
      const hanging = vi.fn().mockImplementation((_: unknown, init: RequestInit) => new Promise((_resolve, reject) => {
        init.signal?.addEventListener('abort', () => reject(init.signal?.reason))
      }))
      let outcome: unknown = 'pending'
      watchedFetch(hanging, new EventTarget())('/api/v1/teams').catch(error => { outcome = error })
      await vi.advanceTimersByTimeAsync(29_999)
      expect(outcome).toBe('pending')
      await vi.advanceTimersByTimeAsync(1)
      expect(outcome).toMatchObject({ name: 'TimeoutError' })
    } finally {
      vi.useRealTimers()
    }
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
    // A caller that brings its own signal still gets the timeout.
    const calm = new AbortController()
    await expect(watchedFetch(hanging, new EventTarget(), 20)('/api/v1/teams', { signal: calm.signal })).rejects.toMatchObject({ name: 'TimeoutError' })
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

  it('checks for a newer build when the tab returns, at most once a minute, and tells once', async () => {
    let clock = 0
    const doc = Object.assign(new EventTarget(), { visibilityState: 'hidden' as DocumentVisibilityState })
    const win = new EventTarget()
    const told = vi.fn()
    win.addEventListener(UPDATE_AVAILABLE, told)
    const request = vi.fn().mockResolvedValue(res(200, { build: 'b' }))
    watchVersion('a', request, doc as never, win as never, () => clock)
    doc.dispatchEvent(new Event('visibilitychange'))
    expect(request).not.toHaveBeenCalled()
    doc.visibilityState = 'visible'
    doc.dispatchEvent(new Event('visibilitychange'))
    await vi.waitFor(() => expect(told).toHaveBeenCalledTimes(1))
    clock = 30_000
    win.dispatchEvent(new Event('focus'))
    expect(request).toHaveBeenCalledTimes(1)
    clock = 120_000
    win.dispatchEvent(new Event('focus'))
    await new Promise(resolve => setTimeout(resolve, 0))
    expect(request).toHaveBeenCalledTimes(1)
    expect(told).toHaveBeenCalledTimes(1)

    // The minute holds before anything was told, too: a build that is not newer is asked for again only a minute later.
    let later = 0
    const sameDoc = Object.assign(new EventTarget(), { visibilityState: 'visible' as DocumentVisibilityState })
    const sameWin = new EventTarget()
    const same = vi.fn().mockImplementation(() => Promise.resolve(res(200, { build: 'a' })))
    watchVersion('a', same, sameDoc as never, sameWin as never, () => later)
    sameWin.dispatchEvent(new Event('focus'))
    later = 59_999
    sameWin.dispatchEvent(new Event('focus'))
    expect(same).toHaveBeenCalledTimes(1)
    later = 60_000
    sameWin.dispatchEvent(new Event('focus'))
    expect(same).toHaveBeenCalledTimes(2)
  })
})

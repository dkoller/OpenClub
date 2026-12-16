/**
 * One place for what every API call needs (review of 2026-11-28), installed once over `fetch` so the ~70 calls keep
 * their simple signatures:
 * - a 401 from the API means the session has ended: the app is told once, and shows the sign-in again instead of
 *   "no permission" on whatever the person touched next;
 * - every API call gives up after [TIMEOUT_MS], so a hanging connection ends in the page's own error message;
 * - coming back to the tab (at most once a minute) checks whether a newer version was deployed, and the app offers a
 *   reload: an open tab keeps running the old code otherwise, and its strict response checks refuse new fields.
 */

export const SIGNED_OUT = 'openclub:signed-out'
export const UPDATE_AVAILABLE = 'openclub:update-available'
export const TIMEOUT_MS = 30_000

/** Paths whose 401 is an ordinary answer, not an ended session: the sign-in check itself and the public reads. */
const expectedUnauthenticated = /^\/api\/v1\/(session|public\/|join-requests|calendar\/)/

declare const __BUILD_ID__: string

/** Wraps [original] (the browser's fetch) for calls to `/api/`; everything else passes through unchanged. */
export function watchedFetch(original: typeof fetch, events: EventTarget = window, timeoutMs = TIMEOUT_MS): typeof fetch {
  let signedOut = false
  return async (input, init) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url
    const path = url.startsWith('/') ? url : new URL(url, window.location.origin).pathname
    if (!path.startsWith('/api/')) return original(input, init)
    // Our own controller rather than AbortSignal.any, which older phones lack; the timer covers reaching the server
    // and the response headers.
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(new DOMException('The server did not answer in time', 'TimeoutError')), timeoutMs)
    const caller = init?.signal
    if (caller?.aborted) controller.abort(caller.reason)
    else caller?.addEventListener('abort', () => controller.abort(caller.reason), { once: true })
    let response: Response
    try {
      response = await original(input, { ...init, signal: controller.signal })
    } finally {
      clearTimeout(timer)
    }
    if (response.status === 401 && !expectedUnauthenticated.test(path)) {
      if (!signedOut) { signedOut = true; events.dispatchEvent(new Event(SIGNED_OUT)) }
    } else if (response.ok) {
      signedOut = false
    }
    return response
  }
}

/** True when the deployed build (`/version.json`, written by the build) differs from the running one. */
export async function newerVersion(running: string, request: typeof fetch = fetch): Promise<boolean> {
  try {
    const response = await request('/version.json', { cache: 'no-store' })
    if (!response.ok) return false
    const body: unknown = await response.json()
    return typeof body === 'object' && body !== null && 'build' in body && typeof body.build === 'string' && body.build !== running
  } catch {
    return false
  }
}

/** Installs [watchedFetch] and the version check (on returning to the tab). */
export function installNetworkWatch() {
  const original = window.fetch.bind(window)
  window.fetch = watchedFetch(original)
  const running = typeof __BUILD_ID__ === 'string' ? __BUILD_ID__ : 'dev'
  if (running !== 'dev') watchVersion(running, original, document, window)
}

/**
 * Asks for the deployed build when the tab becomes visible again or gets focus, at most once a minute, and tells
 * [win] once ([UPDATE_AVAILABLE]) when it differs from [running].
 */
export function watchVersion(running: string, request: typeof fetch,
  doc: Pick<Document, 'addEventListener' | 'visibilityState'>, win: Pick<Window, 'addEventListener' | 'dispatchEvent'>,
  now: () => number = Date.now) {
  let last = -Infinity
  let told = false
  const check = () => {
    if (told || now() - last < 60_000) return
    last = now()
    void newerVersion(running, request).then(newer => {
      if (newer && !told) { told = true; win.dispatchEvent(new Event(UPDATE_AVAILABLE)) }
    })
  }
  doc.addEventListener('visibilitychange', () => { if (doc.visibilityState === 'visible') check() })
  win.addEventListener('focus', check)
}

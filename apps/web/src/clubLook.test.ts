import { describe, expect, it, vi } from 'vitest'
import { accentPalette, applyColour, applyStyle, contrastWithWhite, palette, readable, removeLogo, setLook, uploadLogo } from './clubLook'

const res = (status: number) => ({ ok: status >= 200 && status < 300, status }) as Response

describe('club colour rules', () => {
  it('measures white text on the colour as WCAG does', () => {
    expect(contrastWithWhite('#000000')).toBeCloseTo(21, 1)
    expect(contrastWithWhite('#ffffff')).toBeCloseTo(1, 1)
    expect(readable('#0e5c63')).toBe(true)
    expect(readable('#ffcc00')).toBe(false)
    expect(readable('#0E5C63')).toBe(false)
  })

  it('derives a darker and a light shade', () => {
    const colours = palette('#0e5c63')
    expect(colours.club).toBe('#0e5c63')
    expect(contrastWithWhite(colours.clubDark)).toBeGreaterThan(contrastWithWhite('#0e5c63'))
    expect(contrastWithWhite(colours.clubSoft)).toBeLessThan(1.3)
  })

  it('derives accent palette with auto text colour', () => {
    const dark = accentPalette('#13559d')
    expect(dark.accentText).toBe('#ffffff')
    const light = accentPalette('#fbd314')
    expect(light.accentText).toBe('#000000')
    expect(light.accent).toBe('#fbd314')
  })
})

describe('club colour and logo writes', () => {
  it('sends colours and style as JSON with the CSRF token', async () => {
    const request = vi.fn().mockResolvedValue(res(204))
    expect(await setLook({ brandColor: '#8b0000', accentColor: '#fbd314', headingStyle: 'slab', buttonShape: 'pill' }, 'token', request)).toBe('ok')
    expect(request).toHaveBeenCalledWith('/api/v1/club/brand-color', expect.objectContaining({
      method: 'PUT', body: '{"brandColor":"#8b0000","accentColor":"#fbd314","headingStyle":"slab","buttonShape":"pill"}', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': 'token' } }))
  })

  it('sends the picture itself with its type, and removes it', async () => {
    const request = vi.fn().mockResolvedValue(res(204))
    const picture = new Blob([new Uint8Array([0x89, 0x50])], { type: 'image/png' })
    expect(await uploadLogo(picture, 'token', request)).toBe('ok')
    expect(request.mock.calls[0][1]).toMatchObject({ method: 'PUT', body: picture, headers: { 'Content-Type': 'image/png', 'X-CSRF-Token': 'token' } })
    expect(await removeLogo('token', request)).toBe('ok')
    expect(request.mock.calls[1][1]).toMatchObject({ method: 'DELETE' })
  })

  it('maps refusals the same way as everywhere', async () => {
    for (const [status, outcome] of [[400, 'invalid'], [401, 'denied'], [403, 'denied'], [503, 'failed']] as const) {
      expect(await setLook({ brandColor: null, accentColor: null, headingStyle: 'standard', buttonShape: 'standard' }, 'token', vi.fn().mockResolvedValue(res(status)))).toBe(outcome)
    }
  })
})

describe('applyColour', () => {
  const page = () => {
    const values = new Map<string, string>()
    const root = { style: { setProperty: (name: string, value: string) => values.set(name, value),
      removeProperty: (name: string) => values.delete(name) } } as unknown as HTMLElement
    return { values, root }
  }

  it('sets the club colour and the accent independently', () => {
    const { values, root } = page()
    applyColour('#8b0000', '#fbd314', root)
    expect(values.get('--club')).toBe('#8b0000')
    expect(values.get('--accent')).toBe('#fbd314')
    expect(values.get('--accent-text')).toBe('#000000')
  })

  it('leaves the accent to the stylesheet (the club colour) without one', () => {
    const { values, root } = page()
    applyColour('#8b0000', null, root)
    expect(values.get('--club')).toBe('#8b0000')
    expect([...values.keys()].filter(name => name.startsWith('--accent'))).toEqual([])
  })

  it('clears what was set, and refuses an unreadable club colour', () => {
    const { values, root } = page()
    applyColour('#8b0000', '#fbd314', root)
    applyColour(null, null, root)
    expect(values.size).toBe(0)
    applyColour('#ffcc00', '#fbd314', root)
    expect(values.has('--club')).toBe(false)
    expect(values.get('--accent')).toBe('#fbd314')
  })
})

describe('applyStyle', () => {
  const page = () => ({ dataset: {} as Record<string, string> }) as unknown as HTMLElement & { dataset: Record<string, string> }

  it('sets the style for the stylesheet and removes it for standard', () => {
    const root = page()
    applyStyle('slab', 'pill', root)
    expect(root.dataset).toEqual({ heading: 'slab', button: 'pill' })
    applyStyle('standard', 'pill', root)
    expect(root.dataset).toEqual({ button: 'pill' })
    applyStyle('standard', 'standard', root)
    expect(root.dataset).toEqual({})
  })
})

import { afterEach, describe, expect, it, vi } from 'vitest'
import { preferredLanguage, readPreferredLanguage, supportedLanguage } from './language'

describe('OpenClub language selection', () => {
  it('accepts the four supported primary language tags', () => {
    expect(supportedLanguage('de-CH')).toBe('de')
    expect(supportedLanguage('EN-us')).toBe('en')
    expect(supportedLanguage('fr_CH')).toBe('fr')
    expect(supportedLanguage('it')).toBe('it')
    expect(supportedLanguage('es')).toBeNull()
    expect(supportedLanguage(null)).toBeNull()
  })

  it('prefers saved selection and falls back safely', () => {
    expect(preferredLanguage('it', 'de-CH')).toBe('it')
    expect(preferredLanguage(null, 'fr-CH')).toBe('fr')
    expect(preferredLanguage('unknown', 'en-US')).toBe('en')
    expect(preferredLanguage(null, 'es-ES')).toBe('de')
  })

  afterEach(() => { vi.unstubAllGlobals() })

  it('reads the choice the app saves on this device', () => {
    const saved = new Map([['openclub.language', 'it']])
    vi.stubGlobal('window', { localStorage: { getItem: (key: string) => saved.get(key) ?? null } })
    vi.stubGlobal('navigator', { language: 'fr-CH' })
    expect(readPreferredLanguage()).toBe('it')
    saved.clear()
    expect(readPreferredLanguage()).toBe('fr')
    vi.stubGlobal('window', { get localStorage(): Storage { throw new Error('blocked') } })
    expect(readPreferredLanguage()).toBe('fr')
  })
})

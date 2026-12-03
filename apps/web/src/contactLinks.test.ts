import { describe, expect, it } from 'vitest'
import { mailtoHref, telHref } from './contactLinks'

describe('contact links', () => {
  it('keeps an ordinary address and escapes what would add fields to the email', () => {
    expect(mailtoHref('anna.muster@example.invalid')).toBe('mailto:anna.muster@example.invalid')
    expect(mailtoHref('a?cc=x@example.invalid&body=hi#x%')).toBe('mailto:a%3Fcc=x@example.invalid%26body=hi%23x%25')
  })
  it('removes spaces from phone numbers', () => {
    expect(telHref('+41 79 000 00 01')).toBe('tel:+41790000001')
  })
})

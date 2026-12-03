/**
 * Link targets for an email address or a phone number shown in the app. A `?`, `&`, `#` or `%` in an address (which
 * the server's address check allows) is escaped, so an address typed into the public join form cannot add a
 * subject, copy or text to the editor's new email (security review 2026-12-03).
 */
export const mailtoHref = (address: string) => `mailto:${address.replace(/[?&#%]/g, encodeURIComponent)}`

/** A `tel:` link without spaces. */
export const telHref = (phone: string) => `tel:${phone.replace(/\s/g, '')}`

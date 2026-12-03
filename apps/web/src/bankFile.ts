import type { Fee } from './fees'

/**
 * Reading the bank's camt.054 or camt.053 file in the browser (OpenAPI 1.46.0, decision 97). The file never leaves
 * this device: only the references that match an open fee with the same amount are sent to mark them paid.
 */

/** One booked credit: its payment reference (QR or creditor reference), amount and booking date. */
export type BankPayment = { reference: string | null; amountCents: number | null; currency: string | null; bookedOn: string | null }

/** An XML element as far as a bank file needs it: local name (prefix dropped), attributes, children and text. */
type XmlElement = { name: string; attributes: Record<string, string>; children: XmlElement[]; text: string }

const entities: Record<string, string> = { lt: '<', gt: '>', amp: '&', quot: '"', apos: "'" }
const decode = (value: string) => value.replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-z]+);/g, (whole, code: string) =>
  code.startsWith('#x') ? String.fromCodePoint(parseInt(code.slice(2), 16))
    : code.startsWith('#') ? String.fromCodePoint(Number(code.slice(1))) : entities[code] ?? whole)
const localName = (name: string) => name.slice(name.indexOf(':') + 1)

/**
 * A small, strict reader for well-formed XML without a document type: enough for camt files, with no network access
 * or entity expansion, and it runs the same in the browser and in the unit tests (which have no DOM).
 */
export function readXml(xml: string): XmlElement {
  const token = /<!--[\s\S]*?-->|<\?[\s\S]*?\?>|<!\[CDATA\[([\s\S]*?)\]\]>|<\/([^\s>]+)\s*>|<([^\s/>!?]+)((?:\s+[^\s=/>]+\s*=\s*(?:"[^"]*"|'[^']*'))*)\s*(\/?)>|([^<]+)/y
  const stack: XmlElement[] = []
  let root: XmlElement | undefined
  let match: RegExpExecArray | null
  token.lastIndex = 0
  while (token.lastIndex < xml.length) {
    if (!(match = token.exec(xml))) throw new Error('Not well-formed XML')
    const [whole, cdata, closing, opening, attributeText, selfClosing, characters] = match
    const parent = stack[stack.length - 1]
    if (whole.startsWith('<!--') || whole.startsWith('<?')) continue
    if (cdata !== undefined || characters !== undefined) {
      const value = cdata ?? decode(characters!)
      if (parent) parent.text += value
      else if (value.trim()) throw new Error('Text outside the root element')
    } else if (closing !== undefined) {
      if (!parent || parent.name !== localName(closing)) throw new Error('Mismatched closing tag')
      stack.pop()
    } else {
      if (!parent && root) throw new Error('A second root element')
      const attributes: Record<string, string> = {}
      for (const [, name, double, single] of attributeText.matchAll(/([^\s=]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) {
        attributes[name] = decode(double ?? single ?? '')
      }
      const element: XmlElement = { name: localName(opening), attributes, children: [], text: '' }
      if (parent) parent.children.push(element); else root = element
      if (!selfClosing) stack.push(element)
    }
  }
  if (!root || stack.length > 0) throw new Error('Not well-formed XML')
  return root
}

const children = (element: XmlElement, name: string) => element.children.filter(child => child.name === name)
function find(element: XmlElement | undefined, ...path: string[]): XmlElement | undefined {
  let current = element
  for (const name of path) current = current ? children(current, name)[0] : undefined
  return current
}
const text = (element: XmlElement | undefined) => element?.text.trim() || null

function cents(element: XmlElement | undefined): number | null {
  const value = text(element)
  if (!value || !/^\d{1,9}(\.\d{1,2})?$/.test(value)) return null
  const [francs, rest = ''] = value.split('.')
  return Number(francs) * 100 + Number(rest.padEnd(2, '0'))
}

/** The credits of a camt.054 (notification) or camt.053 (statement); throws for anything else. Reversals are left out. */
export function parseCamt(xml: string): BankPayment[] {
  const root = readXml(xml)
  if (root.name !== 'Document' || !Object.entries(root.attributes).some(([name, value]) =>
    (name === 'xmlns' || name.startsWith('xmlns:')) && /^urn:iso:std:iso:20022:tech:xsd:camt\.05[34]\./.test(value))) {
    throw new Error('Not a camt.053 or camt.054 file')
  }
  const notification = find(root, 'BkToCstmrDbtCdtNtfctn')
  const statement = find(root, 'BkToCstmrStmt')
  const reports = notification ? children(notification, 'Ntfctn') : statement ? children(statement, 'Stmt') : []
  const payments: BankPayment[] = []
  for (const entry of reports.flatMap(report => children(report, 'Ntry'))) {
    if (text(find(entry, 'CdtDbtInd')) !== 'CRDT' || text(find(entry, 'RvslInd')) === 'true') continue
    const status = text(find(entry, 'Sts', 'Cd')) ?? text(find(entry, 'Sts'))
    if (status && status !== 'BOOK') continue
    const bookedOn = (text(find(entry, 'BookgDt', 'Dt')) ?? text(find(entry, 'BookgDt', 'DtTm')))?.slice(0, 10) ?? null
    const details = children(entry, 'NtryDtls').flatMap(group => children(group, 'TxDtls'))
    if (details.length === 0) {
      const amount = find(entry, 'Amt')
      payments.push({ reference: null, amountCents: cents(amount), currency: amount?.attributes.Ccy ?? null, bookedOn })
      continue
    }
    for (const detail of details) {
      const indicator = text(find(detail, 'CdtDbtInd'))
      if (indicator && indicator !== 'CRDT') continue
      const amount = find(detail, 'Amt') ?? find(detail, 'AmtDtls', 'TxAmt', 'Amt') ?? (details.length === 1 ? find(entry, 'Amt') : undefined)
      payments.push({
        reference: text(find(detail, 'RmtInf', 'Strd', 'CdtrRefInf', 'Ref')),
        amountCents: cents(amount), currency: amount?.attributes.Ccy ?? null, bookedOn,
      })
    }
  }
  return payments
}

const compact = (reference: string) => reference.replace(/\s+/g, '').toUpperCase()

export type Matching = {
  /** An open fee with this reference and exactly this amount in CHF: these are sent. */
  matched: { reference: string; paidOn: string; fee: Fee }[]
  /** The fee is marked paid already, or this file pays it twice. */
  paid: { payment: BankPayment; fee: Fee }[]
  /** The reference fits a fee, but the amount or currency does not: check by hand. */
  differs: { payment: BankPayment; fee: Fee }[]
  /** No fee of this period has this reference (or the credit has none). */
  unknown: BankPayment[]
}

/** Sorts the credits against the period's fees; [today] (YYYY-MM-DD) stands in for a missing booking date. */
export function matchPayments(payments: BankPayment[], fees: Fee[], today: string): Matching {
  const byReference = new Map(fees.filter(fee => fee.reference && fee.amountCents !== null)
    .map(fee => [compact(fee.reference!), fee] as const))
  const result: Matching = { matched: [], paid: [], differs: [], unknown: [] }
  const taken = new Set<string>()
  for (const payment of payments) {
    const fee = payment.reference ? byReference.get(compact(payment.reference)) : undefined
    if (!fee) result.unknown.push(payment)
    else if (fee.paidOn || taken.has(fee.memberId)) result.paid.push({ payment, fee })
    else if (payment.currency !== 'CHF' || payment.amountCents !== fee.amountCents) result.differs.push({ payment, fee })
    else {
      taken.add(fee.memberId)
      result.matched.push({ reference: compact(payment.reference!), paidOn: payment.bookedOn ?? today, fee })
    }
  }
  return result
}

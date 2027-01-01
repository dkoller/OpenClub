import { describe, expect, it } from 'vitest'
import { matchPayments, parseCamt, readXml } from './bankFile'
import type { Fee } from './fees'

// Synthetic bank files: invented references and amounts, shaped like the camt messages Swiss banks deliver.
const notification = `<?xml version="1.0" encoding="UTF-8"?>
<Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <BkToCstmrDbtCdtNtfctn>
    <GrpHdr><MsgId>SYNTHETIC-1</MsgId></GrpHdr>
    <Ntfctn>
      <!-- a QR payment with one transaction -->
      <Ntry>
        <Amt Ccy="CHF">180.00</Amt><CdtDbtInd>CRDT</CdtDbtInd><Sts><Cd>BOOK</Cd></Sts>
        <BookgDt><Dt>2030-01-05</Dt></BookgDt>
        <NtryDtls><TxDtls>
          <Amt Ccy="CHF">180.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
          <RmtInf><Strd><CdtrRefInf><Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp><Ref>000000010000000000000000123</Ref></CdtrRefInf></Strd></RmtInf>
        </TxDtls></NtryDtls>
      </Ntry>
      <!-- a collective entry with two transactions, one with a creditor reference -->
      <Ntry>
        <Amt Ccy="CHF">300.50</Amt><CdtDbtInd>CRDT</CdtDbtInd>
        <BookgDt><DtTm>2030-01-06T08:00:00</DtTm></BookgDt>
        <NtryDtls>
          <TxDtls><AmtDtls><TxAmt><Amt Ccy="CHF">220.5</Amt></TxAmt></AmtDtls>
            <RmtInf><Strd><CdtrRefInf><Ref>RF18 P1M2</Ref></CdtrRefInf></Strd></RmtInf></TxDtls>
          <TxDtls><Amt Ccy="CHF">80.00</Amt><RmtInf><Ustrd>Membership Kim &amp; Lea</Ustrd></RmtInf></TxDtls>
        </NtryDtls>
      </Ntry>
      <Ntry><Amt Ccy="CHF">50.00</Amt><CdtDbtInd>DBIT</CdtDbtInd><BookgDt><Dt>2030-01-07</Dt></BookgDt></Ntry>
      <Ntry><Amt Ccy="CHF">180.00</Amt><CdtDbtInd>CRDT</CdtDbtInd><RvslInd>true</RvslInd></Ntry>
      <Ntry><Amt Ccy="CHF">10.00</Amt><CdtDbtInd>CRDT</CdtDbtInd><Sts>PDNG</Sts></Ntry>
    </Ntfctn>
  </BkToCstmrDbtCdtNtfctn>
</Document>`

const statement = `<Document xmlns:c="urn:iso:std:iso:20022:tech:xsd:camt.053.001.04"><c:BkToCstmrStmt><c:Stmt>
  <c:Ntry><c:Amt Ccy="EUR">180.00</c:Amt><c:CdtDbtInd>CRDT</c:CdtDbtInd><c:BookgDt><c:Dt>2030-02-01</c:Dt></c:BookgDt></c:Ntry>
</c:Stmt></c:BkToCstmrStmt></Document>`

const fee = (memberId: string, reference: string | null, amountCents: number | null, paidOn: string | null = null): Fee =>
  ({ memberId, firstName: memberId, lastName: 'Synthetic', archived: false, amountCents, paidOn, reference })

describe('bank files', () => {
  it('reads the booked credits of a camt.054, with references, amounts and dates', () => {
    expect(parseCamt(notification)).toEqual([
      { reference: '000000010000000000000000123', amountCents: 18000, currency: 'CHF', bookedOn: '2030-01-05' },
      { reference: 'RF18 P1M2', amountCents: 22050, currency: 'CHF', bookedOn: '2030-01-06' },
      { reference: null, amountCents: 8000, currency: 'CHF', bookedOn: '2030-01-06' },
    ])
  })

  it('reads a camt.053 with prefixed names and an entry without details', () => {
    expect(parseCamt(statement)).toEqual([{ reference: null, amountCents: 18000, currency: 'EUR', bookedOn: '2030-02-01' }])
  })

  it('refuses other files and anything that is not well-formed', () => {
    for (const bad of ['', 'not xml', '<Document xmlns="urn:iso:std:iso:20022:tech:xsd:pain.001.001.09"></Document>',
      '<Document><a></b></Document>', '<a/><b/>', '<!DOCTYPE x [<!ENTITY e "x">]><Document/>', '<Document>&e;']) {
      expect(() => parseCamt(bad)).toThrow()
    }
    expect(readXml('<a x="1 &amp; 2"><![CDATA[<b>]]>&#65;&#x42;</a>')).toEqual(
      { name: 'a', attributes: { x: '1 & 2' }, children: [], text: '<b>AB' })
  })

  it('sends only open fees with the same reference and amount, and lists everything else', () => {
    const fees = [fee('ada', '00 00000 10000 00000 00000 00123', 18000), fee('pia', 'RF18 P1M2', 22000),
      fee('kim', 'RF97 P1M3', 8000, '2030-01-01'), fee('lea', null, null), fee('eve', 'RF70 P1M4', 5000)]
    const payments = [...parseCamt(notification),
      { reference: '000000010000000000000000123', amountCents: 18000, currency: 'CHF', bookedOn: null },
      { reference: 'rf97p1m3', amountCents: 8000, currency: 'CHF', bookedOn: '2030-01-08' },
      { reference: 'RF70 P1M4', amountCents: 5000, currency: 'EUR', bookedOn: '2030-01-08' }]
    const matching = matchPayments(payments, fees, '2030-01-09')
    expect(matching.matched).toEqual([{ reference: '000000010000000000000000123', paidOn: '2030-01-05', fee: fees[0] }])
    expect(matching.differs.map(item => item.fee.memberId)).toEqual(['pia', 'eve'])
    expect(matching.paid.map(item => item.fee.memberId)).toEqual(['ada', 'kim'])
    expect(matching.unknown).toEqual([{ reference: null, amountCents: 8000, currency: 'CHF', bookedOn: '2030-01-06' }])
  })
})

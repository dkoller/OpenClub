import { useEffect, useState, type FormEvent } from 'react'
import { Reveal } from './Reveal'
import { formatDate } from './dates'
import type { Language } from './language'
import {
  createPeriod, deletePeriod, formatFrancs, markPaidByReference, parseFrancs, readFees, readPeriods, removeFee, setFee, today,
  type Fee, type FeeFilter, type FeeOutcome, type FeePeriod, type MarkedPaid,
} from './fees'
import { matchPayments, parseCamt, type Matching } from './bankFile'
import { PaymentDetailsForm } from './PaymentDetailsForm'

const fill = (text: string, values: Record<string, string>) =>
  text.replace(/\{(\w+)\}/g, (_, key: string) => values[key] ?? '')

const words = {
  de: { childAmount: 'Kinder unter dem Erwachsenenalter (CHF, leer: gleich)', playerAmount: 'Erwachsene Spieler (CHF, leer: gleich)', groupsHint: 'Kinder und erwachsene Spieler zahlen diesen Betrag, ausser Sie geben unten einen eigenen an; 0 heisst kein Beitrag.', kids: 'Kinder', players: 'erwachsene Spieler', others: 'übrige', noFee: 'kein Beitrag', bankFile: 'Bankdatei einlesen (camt.054/053)', bankFileLabel: 'Datei aus dem E-Banking', bankFileHint: 'Die Datei bleibt auf diesem Gerät; gesendet werden nur die Referenzen von Zahlungen, die genau zu einem offenen Beitrag passen.', unreadable: 'Das ist keine camt.054- oder camt.053-Datei.', matchedN: '{n} Zahlungen passen zu offenen Beiträgen.', markN: '{n} als bezahlt markieren', differsTitle: 'Betrag weicht ab – von Hand prüfen', unknownTitle: 'In dieser Periode nicht gefunden', alreadyN: '{n} waren schon als bezahlt markiert.', markedResult: 'Als bezahlt markiert: {marked}. Schon bezahlt: {already}. Nicht gefunden: {unknown}.', noReference: 'ohne Referenz', outstanding: '{n} offen · {amount} ausstehend', perMember: 'pro Mitglied', allPaid: 'Alles bezahlt.', newPeriod: 'Neue Beitragsperiode', reference: 'Referenz', title: 'Mitgliederbeiträge', name: 'Bezeichnung', due: 'Fällig am', amount: 'Betrag (CHF)', create: 'Periode erstellen', open: 'Öffnen', close: 'Schliessen', paidOf: 'bezahlt', of: 'von', remove: 'Periode löschen', confirmRemove: 'Endgültig löschen', removeWarning: 'Löscht die Periode mit allen Beiträgen. Zur Bestätigung die Bezeichnung eingeben.', cancel: 'Abbrechen', filter: 'Anzeigen', all: 'Alle', openFilter: 'Offen', paid: 'Bezahlt', excluded: 'Ausgeschlossen', member: 'Mitglied', status: 'Status', paidOn: 'Bezahlt am', unpaid: 'Offen', archived: 'archiviert', markPaid: 'Als bezahlt markieren', markUnpaid: 'Als offen markieren', changeAmount: 'Betrag ändern', save: 'Speichern', exclude: 'Ausschliessen', include: 'Aufnehmen', empty: 'Keine Einträge.', none: 'Noch keine Perioden.', invalid: 'Bitte die Angaben prüfen.', conflict: 'Nicht möglich: Bezeichnung schon vergeben oder Bestätigung falsch.', gone: 'Nicht mehr vorhanden.', failed: 'Aktion fehlgeschlagen.', error: 'Beiträge nicht verfügbar.' },
  en: { childAmount: 'Children under the adult age (CHF, empty: same)', playerAmount: 'Adult players (CHF, empty: same)', groupsHint: 'Children and adult players pay this amount unless you set their own below; 0 means no fee.', kids: 'children', players: 'adult players', others: 'others', noFee: 'no fee', bankFile: 'Read bank file (camt.054/053)', bankFileLabel: 'File from e-banking', bankFileHint: 'The file stays on this device; only the references of payments that exactly fit an open fee are sent.', unreadable: 'This is not a camt.054 or camt.053 file.', matchedN: '{n} payments fit open fees.', markN: 'Mark {n} paid', differsTitle: 'Amount differs – check by hand', unknownTitle: 'Not found in this period', alreadyN: '{n} were marked paid already.', markedResult: 'Marked paid: {marked}. Paid already: {already}. Not found: {unknown}.', noReference: 'no reference', outstanding: '{n} open · {amount} outstanding', perMember: 'per member', allPaid: 'All paid.', newPeriod: 'New fee period', reference: 'Reference', title: 'Membership fees', name: 'Name', due: 'Due date', amount: 'Amount (CHF)', create: 'Create period', open: 'Open', close: 'Close', paidOf: 'paid', of: 'of', remove: 'Delete period', confirmRemove: 'Delete permanently', removeWarning: 'Deletes the period with all its fees. Type its name to confirm.', cancel: 'Cancel', filter: 'Show', all: 'All', openFilter: 'Open', paid: 'Paid', excluded: 'Excluded', member: 'Member', status: 'Status', paidOn: 'Paid on', unpaid: 'Open', archived: 'archived', markPaid: 'Mark paid', markUnpaid: 'Mark unpaid', changeAmount: 'Change amount', save: 'Save', exclude: 'Exclude', include: 'Include', empty: 'No entries.', none: 'No periods yet.', invalid: 'Please check the details.', conflict: 'Not possible: the name is taken or the confirmation does not match.', gone: 'No longer exists.', failed: 'Action failed.', error: 'Fees unavailable.' },
  fr: { childAmount: 'Enfants mineurs (CHF, vide : identique)', playerAmount: 'Joueurs adultes (CHF, vide : identique)', groupsHint: 'Les enfants et les joueurs adultes paient ce montant, sauf si vous en indiquez un autre ci-dessous ; 0 signifie aucune cotisation.', kids: 'enfants', players: 'joueurs adultes', others: 'autres', noFee: 'aucune cotisation', bankFile: 'Lire le fichier bancaire (camt.054/053)', bankFileLabel: 'Fichier de l’e-banking', bankFileHint: 'Le fichier reste sur cet appareil ; seules les références des paiements correspondant exactement à une cotisation ouverte sont envoyées.', unreadable: 'Ce n’est pas un fichier camt.054 ou camt.053.', matchedN: '{n} paiements correspondent à des cotisations ouvertes.', markN: 'Marquer {n} comme payées', differsTitle: 'Montant différent – à vérifier à la main', unknownTitle: 'Introuvable dans cette période', alreadyN: '{n} étaient déjà marquées payées.', markedResult: 'Marquées payées : {marked}. Déjà payées : {already}. Introuvables : {unknown}.', noReference: 'sans référence', outstanding: '{n} ouvertes · {amount} en attente', perMember: 'par membre', allPaid: 'Tout est payé.', newPeriod: 'Nouvelle période de cotisation', reference: 'Référence', title: 'Cotisations', name: 'Nom', due: 'Échéance', amount: 'Montant (CHF)', create: 'Créer la période', open: 'Ouvrir', close: 'Fermer', paidOf: 'payées', of: 'sur', remove: 'Supprimer la période', confirmRemove: 'Supprimer définitivement', removeWarning: 'Supprime la période et toutes ses cotisations. Saisissez son nom pour confirmer.', cancel: 'Annuler', filter: 'Afficher', all: 'Toutes', openFilter: 'Ouvertes', paid: 'Payées', excluded: 'Exclus', member: 'Membre', status: 'Statut', paidOn: 'Payée le', unpaid: 'Ouverte', archived: 'archivé', markPaid: 'Marquer payée', markUnpaid: 'Marquer ouverte', changeAmount: 'Modifier le montant', save: 'Enregistrer', exclude: 'Exclure', include: 'Inclure', empty: 'Aucune entrée.', none: 'Aucune période.', invalid: 'Vérifiez les informations.', conflict: 'Impossible : nom déjà utilisé ou confirmation incorrecte.', gone: 'N’existe plus.', failed: 'L’action a échoué.', error: 'Cotisations indisponibles.' },
  it: { childAmount: 'Bambini minorenni (CHF, vuoto: uguale)', playerAmount: 'Giocatori adulti (CHF, vuoto: uguale)', groupsHint: 'Bambini e giocatori adulti pagano questo importo, salvo indicarne uno proprio qui sotto; 0 significa nessuna quota.', kids: 'bambini', players: 'giocatori adulti', others: 'altri', noFee: 'nessuna quota', bankFile: 'Leggi il file bancario (camt.054/053)', bankFileLabel: 'File dall’e-banking', bankFileHint: 'Il file resta su questo dispositivo; si inviano solo i riferimenti dei pagamenti che corrispondono esattamente a una quota aperta.', unreadable: 'Non è un file camt.054 o camt.053.', matchedN: '{n} pagamenti corrispondono a quote aperte.', markN: 'Segna {n} come pagate', differsTitle: 'Importo diverso – da verificare a mano', unknownTitle: 'Non trovato in questo periodo', alreadyN: '{n} erano già segnate come pagate.', markedResult: 'Segnate come pagate: {marked}. Già pagate: {already}. Non trovate: {unknown}.', noReference: 'senza riferimento', outstanding: '{n} aperte · {amount} in sospeso', perMember: 'per membro', allPaid: 'Tutto pagato.', newPeriod: 'Nuovo periodo di quote', reference: 'Riferimento', title: 'Quote sociali', name: 'Nome', due: 'Scadenza', amount: 'Importo (CHF)', create: 'Crea periodo', open: 'Apri', close: 'Chiudi', paidOf: 'pagate', of: 'su', remove: 'Elimina periodo', confirmRemove: 'Elimina definitivamente', removeWarning: 'Elimina il periodo con tutte le quote. Digita il nome per confermare.', cancel: 'Annulla', filter: 'Mostra', all: 'Tutte', openFilter: 'Aperte', paid: 'Pagate', excluded: 'Esclusi', member: 'Membro', status: 'Stato', paidOn: 'Pagata il', unpaid: 'Aperta', archived: 'archiviato', markPaid: 'Segna pagata', markUnpaid: 'Segna aperta', changeAmount: 'Modifica importo', save: 'Salva', exclude: 'Escludi', include: 'Includi', empty: 'Nessuna voce.', none: 'Nessun periodo.', invalid: 'Controlla i dati.', conflict: 'Non possibile: nome già usato o conferma errata.', gone: 'Non esiste più.', failed: 'Azione non riuscita.', error: 'Quote non disponibili.' },
} satisfies Record<Language, Record<string, string>>

type Notice = 'invalid' | 'conflict' | 'gone' | 'failed'

/**
 * Membership fees for holders of MANAGE_FEES (OpenAPI 1.12.0): periods with totals, each member's fee and payment.
 * Below them the club's payment details for QR bills and, per member, the reference on the bill (1.26.0).
 * Hidden for everyone else. Tracking only: nothing here moves money; payments are marked by hand or from the bank's
 * camt file read in the browser (1.46.0).
 */
export function FeeAdmin({ language, csrfToken }: { language: Language; csrfToken: string }) {
  const t = words[language]
  const [periods, setPeriods] = useState<FeePeriod[] | null>(null)
  const [state, setState] = useState<'loading' | 'ready' | 'denied' | 'error'>('loading')
  const [revision, setRevision] = useState(0)
  const [name, setName] = useState('')
  const [due, setDue] = useState('')
  const [amount, setAmount] = useState('')
  const [childAmount, setChildAmount] = useState('')
  const [playerAmount, setPlayerAmount] = useState('')
  const [openId, setOpenId] = useState<string | null>(null)
  const [filter, setFilter] = useState<FeeFilter>('all')
  const [fees, setFees] = useState<Fee[] | null>(null)
  const [editing, setEditing] = useState<{ memberId: string; amount: string } | null>(null)
  const [deleting, setDeleting] = useState<{ id: string; confirmation: string } | null>(null)
  const [notice, setNotice] = useState<Notice | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    let active = true
    readPeriods().then(result => {
      if (!active) return
      if (result === 'denied') { setState('denied'); return }
      setPeriods(result); setState('ready')
    }).catch(() => { if (active) setState('error') })
    return () => { active = false }
  }, [revision])

  useEffect(() => {
    if (!openId) return
    let active = true
    setFees(null)
    readFees(openId, filter).then(result => {
      if (active) setFees(result === 'denied' ? [] : result)
    }).catch(() => { if (active) setNotice('failed') })
    return () => { active = false }
  }, [openId, filter, revision])

  async function run(action: () => Promise<FeeOutcome>) {
    setBusy(true); setNotice(null)
    try {
      const outcome = await action()
      if (outcome === 'denied') { setState('denied'); return false }
      if (outcome !== 'ok') { setNotice(outcome === 'not-found' ? 'gone' : outcome); return false }
      setRevision(value => value + 1)
      return true
    } catch { setNotice('failed'); return false } finally { setBusy(false) }
  }

  async function create(event: FormEvent) {
    event.preventDefault()
    const cents = parseFrancs(amount)
    // 1.46.0: an empty group field means the same amount; 0 means that group pays no fee.
    const group = (value: string) => value.trim() === '' ? null : parseFrancs(value)
    const children = group(childAmount)
    const players = group(playerAmount)
    if (cents === null || (childAmount.trim() && children === null) || (playerAmount.trim() && players === null)) { setNotice('invalid'); return }
    if (await run(() => createPeriod(name, due, { amountCents: cents, childAmountCents: children, playerAmountCents: players }, csrfToken))) {
      setName(''); setDue(''); setAmount(''); setChildAmount(''); setPlayerAmount('')
    }
  }

  async function saveAmount(event: FormEvent, fee: Fee) {
    event.preventDefault()
    if (!openId || !editing) return
    const cents = parseFrancs(editing.amount)
    if (cents === null) { setNotice('invalid'); return }
    if (await run(() => setFee(openId, fee.memberId, cents, fee.paidOn, csrfToken))) setEditing(null)
  }

  if (state === 'denied') return null
  const period = periods?.find(item => item.id === openId)
  return (
    <section aria-label={t.title}>
      <h2>{t.title}</h2>
      {state === 'loading' && <p role="status">…</p>}
      {state === 'error' && <p role="alert">{t.error}</p>}
      {state === 'ready' && periods?.length === 0 && <p>{t.none}</p>}
      {/* One card per season: what is still open comes first, then the paid count with a bar, then the actions. */}
      {state === 'ready' && periods && periods.length > 0 && <ul className="plain stack">{periods.map(item => <li key={item.id} className="card pad stack period">
        <div>
          <h3>{item.name}</h3>
          <p className="muted">{t.due} {formatDate(item.dueDate)} · {item.childAmountCents === null && item.playerAmountCents === null
            ? <>{formatFrancs(item.amountCents, language)} {t.perMember}</>
            : [[t.kids, item.childAmountCents ?? item.amountCents], [t.players, item.playerAmountCents ?? item.amountCents], [t.others, item.amountCents]]
              .map(([label, value]) => `${label} ${value === 0 ? t.noFee : formatFrancs(value as number, language)}`).join(' · ')}</p>
        </div>
        <p className="period-open">{item.paid >= item.members ? t.allPaid : fill(t.outstanding, {
          n: String(item.members - item.paid), amount: formatFrancs(item.totalCents - item.paidCents, language) })}</p>
        <div className="bar" aria-hidden="true"><span style={{ width: `${item.members ? Math.round(100 * item.paid / item.members) : 0}%` }} /></div>
        <p className="muted small">{item.paid} {t.of} {item.members} {t.paidOf} ({formatFrancs(item.paidCents, language)} {t.of} {formatFrancs(item.totalCents, language)})</p>
        <div className="actions">
          <button type="button" className="btn primary" aria-expanded={openId === item.id} onClick={() => {
            setOpenId(openId === item.id ? null : item.id); setFilter('all'); setEditing(null); setNotice(null)
          }}>{openId === item.id ? t.close : t.open}</button>
          <button type="button" className="danger-quiet" disabled={busy} onClick={() => setDeleting({ id: item.id, confirmation: '' })}>{t.remove}</button>
        </div>
        {deleting?.id === item.id && <form onSubmit={event => {
          event.preventDefault()
          void run(() => deletePeriod(item.id, deleting.confirmation, csrfToken)).then(done => {
            if (done) { setDeleting(null); if (openId === item.id) setOpenId(null) }
          })
        }}>
          <p>{t.removeWarning}</p>
          <label>{t.name}<input value={deleting.confirmation} autoComplete="off" required
            onChange={event => setDeleting({ id: item.id, confirmation: event.target.value })} /></label>
          <button type="submit" disabled={busy || deleting.confirmation !== item.name}>{t.confirmRemove}</button>
          <button type="button" onClick={() => setDeleting(null)}>{t.cancel}</button>
        </form>}
      </li>)}</ul>}
      {period && <section aria-label={period.name} className="card pad stack">
        <h3>{period.name}</h3>
        <Reveal label={t.bankFile} quiet>
          <BankFileReader period={period} language={language} csrfToken={csrfToken} t={t} onDone={() => setRevision(value => value + 1)} />
        </Reveal>
        <label>{t.filter}<select value={filter} onChange={event => setFilter(event.target.value as FeeFilter)}>
          <option value="all">{t.all}</option><option value="open">{t.openFilter}</option>
          <option value="paid">{t.paid}</option><option value="excluded">{t.excluded}</option>
        </select></label>
        {fees === null ? <p role="status">…</p> : fees.length === 0 ? <p>{t.empty}</p>
          : <table className="cards"><thead><tr><th scope="col">{t.member}</th><th scope="col">{t.amount}</th><th scope="col">{t.status}</th><th scope="col">{t.reference}</th><td /></tr></thead>
            <tbody>{fees.map(fee => <tr key={fee.memberId}>
              <th scope="row">{fee.lastName} {fee.firstName}{fee.archived && <> ({t.archived})</>}</th>
              <td data-label={t.amount}>{fee.amountCents === null ? '–' : editing?.memberId === fee.memberId
                ? <form onSubmit={event => { void saveAmount(event, fee) }}>
                  <label>{t.amount}<input inputMode="decimal" value={editing.amount} required
                    onChange={event => setEditing({ memberId: fee.memberId, amount: event.target.value })} /></label>
                  <button type="submit" disabled={busy}>{t.save}</button>
                  <button type="button" onClick={() => setEditing(null)}>{t.cancel}</button>
                </form> : formatFrancs(fee.amountCents, language)}</td>
              <td data-label={t.status}>{fee.amountCents === null ? t.excluded : fee.paidOn ? `${t.paidOn} ${formatDate(fee.paidOn)}` : t.unpaid}</td>
              <td data-label={t.reference}>{fee.reference ?? '–'}</td>
              <td>{fee.amountCents === null
                ? <button type="button" disabled={busy}
                  onClick={() => { void run(() => setFee(period.id, fee.memberId, period.amountCents, null, csrfToken)) }}>{t.include}</button>
                : <>
                  <button type="button" disabled={busy} onClick={() => {
                    void run(() => setFee(period.id, fee.memberId, fee.amountCents ?? 0, fee.paidOn ? null : today(), csrfToken))
                  }}>{fee.paidOn ? t.markUnpaid : t.markPaid}</button>
                  <button type="button" disabled={busy} onClick={() => setEditing({ memberId: fee.memberId, amount: ((fee.amountCents ?? 0) / 100).toFixed(2) })}>{t.changeAmount}</button>
                  {!fee.archived && <button type="button" disabled={busy}
                    onClick={() => { void run(() => removeFee(period.id, fee.memberId, csrfToken)) }}>{t.exclude}</button>}
                </>}</td>
            </tr>)}</tbody></table>}
      </section>}
      <Reveal label={t.newPeriod}><form onSubmit={event => { void create(event) }}>
        <label>{t.name}<input value={name} maxLength={200} required onChange={event => setName(event.target.value)} /></label>
        <label>{t.due}<input type="date" value={due} required onChange={event => setDue(event.target.value)} /></label>
        <label>{t.amount}<input inputMode="decimal" value={amount} required placeholder="150.00" aria-describedby="fee-groups-hint"
          onChange={event => setAmount(event.target.value)} /></label>
        <p id="fee-groups-hint" className="muted small">{t.groupsHint}</p>
        <label>{t.childAmount}<input inputMode="decimal" value={childAmount} onChange={event => setChildAmount(event.target.value)} /></label>
        <label>{t.playerAmount}<input inputMode="decimal" value={playerAmount} onChange={event => setPlayerAmount(event.target.value)} /></label>
        <button type="submit" disabled={busy}>{t.create}</button>
      </form></Reveal>
      {notice && <p role="alert">{t[notice]}</p>}
      <PaymentDetailsForm language={language} csrfToken={csrfToken} />
    </section>
  )
}

/**
 * The bank's camt.054 or camt.053 file, read on this device (OpenAPI 1.46.0, decision 97): payments whose reference and
 * amount fit an open fee are marked paid on their booking date; everything else is listed to check by hand.
 */
function BankFileReader({ period, language, csrfToken, t, onDone }: {
  period: FeePeriod; language: Language; csrfToken: string; t: (typeof words)[Language]; onDone: () => void
}) {
  const [matching, setMatching] = useState<Matching | null>(null)
  const [state, setState] = useState<'idle' | 'reading' | 'unreadable' | 'failed' | MarkedPaid>('idle')
  const [busy, setBusy] = useState(false)

  async function read(file: File | undefined) {
    setMatching(null)
    if (!file) { setState('idle'); return }
    setState('reading')
    try {
      if (file.size > 5 * 1024 * 1024) throw new Error('Too large')
      const payments = parseCamt(await file.text())
      const fees = await readFees(period.id, 'all')
      if (fees === 'denied') { setState('failed'); return }
      setMatching(matchPayments(payments, fees, today()))
      setState('idle')
    } catch { setState('unreadable') }
  }

  async function mark() {
    if (!matching) return
    setBusy(true)
    try {
      const result = await markPaidByReference(period.id,
        matching.matched.slice(0, 500).map(({ reference, paidOn }) => ({ reference, paidOn })), csrfToken)
      if (typeof result === 'string') { setState('failed'); return }
      setState(result); setMatching(null); onDone()
    } catch { setState('failed') } finally { setBusy(false) }
  }

  const payment = (item: { reference: string | null; amountCents: number | null; currency: string | null; bookedOn: string | null }) =>
    [item.bookedOn ? formatDate(item.bookedOn) : null,
      item.amountCents === null ? null : item.currency === 'CHF' || !item.currency ? formatFrancs(item.amountCents, language) : `${item.currency} ${(item.amountCents / 100).toFixed(2)}`,
      item.reference ?? t.noReference].filter(Boolean).join(' · ')
  return <div className="stack">
    <label>{t.bankFileLabel}<input type="file" accept=".xml,application/xml,text/xml" aria-describedby="bank-file-hint"
      onChange={event => { void read(event.target.files?.[0]) }} /></label>
    <p id="bank-file-hint" className="muted small">{t.bankFileHint}</p>
    {state === 'reading' && <p role="status">…</p>}
    {state === 'unreadable' && <p role="alert">{t.unreadable}</p>}
    {state === 'failed' && <p role="alert">{t.failed}</p>}
    {typeof state === 'object' && <p role="status">{fill(t.markedResult, {
      marked: String(state.marked), already: String(state.alreadyPaid), unknown: String(state.unknown) })}</p>}
    {matching && <>
      <p>{fill(t.matchedN, { n: String(matching.matched.length) })}</p>
      {matching.matched.length > 0 && <button type="button" className="btn primary" disabled={busy} onClick={() => { void mark() }}>
        {fill(t.markN, { n: String(Math.min(matching.matched.length, 500)) })}</button>}
      {matching.paid.length > 0 && <p className="muted">{fill(t.alreadyN, { n: String(matching.paid.length) })}</p>}
      {matching.differs.length > 0 && <><h4>{t.differsTitle}</h4><ul>{matching.differs.map(({ payment: item, fee }, index) =>
        <li key={index}>{fee.lastName} {fee.firstName}: {payment(item)} ({fee.amountCents === null ? '–' : formatFrancs(fee.amountCents, language)})</li>)}</ul></>}
      {matching.unknown.length > 0 && <><h4>{t.unknownTitle}</h4><ul>{matching.unknown.map((item, index) =>
        <li key={index}>{payment(item)}</li>)}</ul></>}
    </>}
  </div>
}

import { useEffect, useRef, useState, type FormEvent } from 'react'
import { formatDayTime } from './dates'
import type { Language } from './language'
import { fetchMemberPage, type Member } from './members'
import { latestLookup } from './roles'
import { useEditorAccess } from './editorAccess'
import { probeGrantAccess } from './grants'
import { listMinorsWithoutGuardian } from './guardians'
import { readNotifications } from './notifications'
import { createInvitation, invitationLink, inviteEveryone, revokeInvitation, unlinkAccount, type BulkInvitations,
  type Invitation, type InvitationRefusal } from './invitations'

const words = {
  de: { byEmail: 'Per E-Mail senden', children: 'Kinder, für die diese Person mit der Annahme erziehungsberechtigt wird', noChildren: 'Kein Kind ohne Erziehungsberechtigte mit diesem Nachnamen.', showAll: 'Alle Kinder ohne Erziehungsberechtigte zeigen', attest: 'Ich habe geprüft, dass diese Person Elternteil oder gesetzlich vertretungsberechtigt ist.', emailed: 'Einladung per E-Mail verschickt.', guardian: 'Ein angekreuztes Kind hat schon zwei Erziehungsberechtigte oder ist nicht mehr minderjährig.', noEmail: 'Dieses Mitglied hat keine E-Mail-Adresse. «Per E-Mail senden» abwählen, um den Link zu erhalten.', emailOff: 'Der Verein verschickt keine E-Mails. «Per E-Mail senden» abwählen, um den Link zu erhalten.', everyone: 'Alle ohne Anmeldung einladen', everyoneHint: 'Schickt allen erwachsenen Mitgliedern, die sich noch nicht anmelden und keine offene Einladung haben, eine Einladung per E-Mail.', everyoneConfirm: 'Einladungen wirklich verschicken', bulk: 'Verschickt: {sent}. Schon eingeladen: {already}. Ohne E-Mail-Adresse: {without}.', bulkOff: 'Der Verein verschickt keine E-Mails.', title: 'Einladungen und Kontoverknüpfung', search: 'Mitglied suchen', find: 'Suchen', member: 'Mitglied', create: 'Einladung erstellen', revoke: 'Einladung widerrufen', unlink: 'Konto trennen', link: 'Einladungslink (wird nur einmal angezeigt)', expires: 'Gültig bis', created: 'Einladung erstellt.', revoked: 'Einladung widerrufen.', unlinked: 'Konto getrennt.', conflict: 'Dieses Mitglied kann nicht eingeladen oder getrennt werden (offene Einladung, bereits verknüpft, Administrator, minderjährig oder archiviert).', error: 'Einladungen nicht verfügbar.', empty: 'Keine Mitglieder gefunden.' },
  en: { byEmail: 'Send by email', children: 'Children this person becomes guardian of on accepting', noChildren: 'No child without a guardian has this last name.', showAll: 'Show all children without a guardian', attest: 'I checked that this person is a parent or legal guardian.', emailed: 'Invitation sent by email.', guardian: 'A ticked child already has two guardians or is no longer a minor.', noEmail: 'This member has no email address. Untick “Send by email” to get the link.', emailOff: 'The club does not send email. Untick “Send by email” to get the link.', everyone: 'Invite everyone without a sign-in', everyoneHint: 'Emails an invitation to every adult member who does not sign in yet and has no open invitation.', everyoneConfirm: 'Really send the invitations', bulk: 'Sent: {sent}. Already invited: {already}. Without email address: {without}.', bulkOff: 'The club does not send email.', title: 'Invitations and account links', search: 'Find member', find: 'Search', member: 'Member', create: 'Create invitation', revoke: 'Revoke invitation', unlink: 'Unlink account', link: 'Invitation link (shown only once)', expires: 'Valid until', created: 'Invitation created.', revoked: 'Invitation revoked.', unlinked: 'Account unlinked.', conflict: 'This member cannot be invited or unlinked (open invitation, already linked, administrator, minor or archived).', error: 'Invitations unavailable.', empty: 'No members found.' },
  fr: { byEmail: 'Envoyer par e-mail', children: 'Enfants dont cette personne devient représentant légal en acceptant', noChildren: 'Aucun enfant sans représentant légal ne porte ce nom.', showAll: 'Afficher tous les enfants sans représentant légal', attest: 'J’ai vérifié que cette personne est parent ou représentant légal.', emailed: 'Invitation envoyée par e-mail.', guardian: 'Un enfant coché a déjà deux représentants légaux ou n’est plus mineur.', noEmail: 'Ce membre n’a pas d’adresse e-mail. Décochez « Envoyer par e-mail » pour obtenir le lien.', emailOff: 'Le club n’envoie pas d’e-mails. Décochez « Envoyer par e-mail » pour obtenir le lien.', everyone: 'Inviter tous les membres sans connexion', everyoneHint: 'Envoie une invitation par e-mail à chaque membre adulte qui ne se connecte pas encore et n’a pas d’invitation ouverte.', everyoneConfirm: 'Vraiment envoyer les invitations', bulk: 'Envoyées : {sent}. Déjà invités : {already}. Sans adresse e-mail : {without}.', bulkOff: 'Le club n’envoie pas d’e-mails.', title: 'Invitations et liaison de compte', search: 'Chercher un membre', find: 'Chercher', member: 'Membre', create: 'Créer une invitation', revoke: 'Révoquer l’invitation', unlink: 'Dissocier le compte', link: 'Lien d’invitation (affiché une seule fois)', expires: 'Valable jusqu’au', created: 'Invitation créée.', revoked: 'Invitation révoquée.', unlinked: 'Compte dissocié.', conflict: 'Ce membre ne peut pas être invité ou dissocié (invitation ouverte, déjà lié, administrateur, mineur ou archivé).', error: 'Invitations indisponibles.', empty: 'Aucun membre trouvé.' },
  it: { byEmail: 'Invia via email', children: 'Bambini di cui questa persona diventa rappresentante legale accettando', noChildren: 'Nessun bambino senza rappresentante legale ha questo cognome.', showAll: 'Mostra tutti i bambini senza rappresentante legale', attest: 'Ho verificato che questa persona è genitore o rappresentante legale.', emailed: 'Invito inviato via email.', guardian: 'Un bambino selezionato ha già due rappresentanti legali o non è più minorenne.', noEmail: 'Questo membro non ha un indirizzo email. Deselezionate «Invia via email» per ottenere il link.', emailOff: 'Il club non invia email. Deselezionate «Invia via email» per ottenere il link.', everyone: 'Invita tutti i membri senza accesso', everyoneHint: 'Invia un invito via email a ogni membro adulto che non accede ancora e non ha un invito aperto.', everyoneConfirm: 'Inviare davvero gli inviti', bulk: 'Inviati: {sent}. Già invitati: {already}. Senza indirizzo email: {without}.', bulkOff: 'Il club non invia email.', title: 'Inviti e collegamento account', search: 'Cerca membro', find: 'Cerca', member: 'Membro', create: 'Crea invito', revoke: 'Revoca invito', unlink: 'Scollega account', link: 'Link di invito (mostrato una sola volta)', expires: 'Valido fino al', created: 'Invito creato.', revoked: 'Invito revocato.', unlinked: 'Account scollegato.', conflict: 'Questo membro non può essere invitato o scollegato (invito aperto, già collegato, amministratore, minorenne o archiviato).', error: 'Inviti non disponibili.', empty: 'Nessun membro trovato.' },
} satisfies Record<Language, Record<string, string>>

export function InvitationAdmin({ language, csrfToken }: { language: Language; csrfToken: string }) {
  const t = words[language]
  const [query, setQuery] = useState('')
  const [members, setMembers] = useState<Member[] | null>(null)
  const [memberId, setMemberId] = useState('')
  const [invitation, setInvitation] = useState<Invitation | null>(null)
  const [message, setMessage] = useState<'created' | 'emailed' | 'revoked' | 'unlinked' | InvitationRefusal | null>(null)
  // 1.45.0: send the link by email, and the children the invitee becomes guardian of (editors attest the relation).
  // Ticked by default when the club sends email at all; otherwise the email choices stay hidden.
  const [emailOn, setEmailOn] = useState(false)
  const [sendEmail, setSendEmail] = useState(false)
  const [minors, setMinors] = useState<Member[] | null>(null)
  const [showAll, setShowAll] = useState(false)
  const [guardianOf, setGuardianOf] = useState<string[]>([])
  const [attested, setAttested] = useState(false)
  const [everyone, setEveryone] = useState<'ask' | 'confirm' | BulkInvitations | 'off'>('ask')
  const [error, setError] = useState(false)
  const [denied, setDenied] = useState(false)
  // Shown only to those who can use it: editors create and revoke invitations (EDIT_MEMBERS), permission
  // managers unlink accounts (MANAGE_PERMISSIONS). Everyone else never sees the form; the server decides anyway.
  const editor = useEditorAccess()
  const [permissions, setPermissions] = useState<'unknown' | 'allowed' | 'denied'>('unknown')
  const [busy, setBusy] = useState(false)
  const [revision, setRevision] = useState(0)
  const lookups = useRef(latestLookup())
  useEffect(() => () => lookups.current.cancel(), [])
  useEffect(() => {
    let active = true
    probeGrantAccess().then(result => { if (active) setPermissions(result) }).catch(() => { if (active) setPermissions('denied') })
    return () => { active = false }
  }, [])

  useEffect(() => {
    if (editor !== 'editor') return
    const controller = new AbortController()
    listMinorsWithoutGuardian(controller.signal).then(list => { setMinors(list === 'denied' ? [] : list) }, () => setMinors([]))
    return () => controller.abort()
  }, [editor, revision])
  useEffect(() => {
    if (editor !== 'editor') return
    let active = true
    readNotifications().then(status => {
      if (!active || status === 'denied') return
      setEmailOn(status.emailEnabled)
      setSendEmail(status.emailEnabled)
    }, () => { /* without the answer the email choices stay hidden */ })
    return () => { active = false }
  }, [editor])

  function select(id: string) {
    setMemberId(id)
    setInvitation(null)
    setMessage(null)
    setGuardianOf([])
    setAttested(false)
    setShowAll(false)
  }

  async function find(event: FormEvent) {
    event.preventDefault()
    const signal = lookups.current.next()
    setError(false)
    setMembers(null)
    select('')
    try {
      const page = await fetchMemberPage(query, undefined, signal)
      if (signal.aborted) return
      if (page === 'denied') { setDenied(true); return }
      setMembers(page.items)
      select(page.items[0]?.id ?? '')
    } catch { if (!signal.aborted) setError(true) }
  }

  async function act(run: () => Promise<'ok' | 'denied' | InvitationRefusal | Invitation>, done: 'revoked' | 'unlinked' | 'created') {
    if (!memberId) return
    setBusy(true)
    setError(false)
    setInvitation(null)
    setMessage(null)
    try {
      const result = await run()
      if (result === 'denied') { setDenied(true); return }
      if (typeof result === 'string' && result !== 'ok') { setMessage(result); return }
      if (typeof result === 'object') {
        setInvitation(result)
        setMessage(result.emailed ? 'emailed' : done)
        if (guardianOf.length > 0) { setGuardianOf([]); setAttested(false); setRevision(value => value + 1) }
        return
      }
      setMessage(done)
    } catch { setError(true) }
    finally { setBusy(false) }
  }

  async function inviteAll() {
    setBusy(true)
    setError(false)
    try {
      const result = await inviteEveryone(csrfToken)
      if (result === 'denied') { setDenied(true); return }
      setEveryone(result === 'email_off' ? 'off' : result)
    } catch { setError(true); setEveryone('ask') }
    finally { setBusy(false) }
  }

  if (denied || (editor !== 'editor' && permissions !== 'allowed')) return null
  const chosen = members?.find(member => member.id === memberId)
  // Children are offered by the chosen member's last name first; "show all" covers families with different names.
  const offered = (minors ?? []).filter(minor => showAll || guardianOf.includes(minor.id) ||
    minor.lastName.localeCompare(chosen?.lastName ?? '', undefined, { sensitivity: 'base' }) === 0)
  const options = editor === 'editor' ? { sendEmail, guardianOf } : undefined
  return (
    <section aria-label={t.title}>
      <h2 className="vh">{t.title}</h2>
      <form className="search" onSubmit={event => { void find(event) }}>
        <label htmlFor="invitation-search">{t.search}</label>
        <input id="invitation-search" maxLength={100} value={query} onChange={event => setQuery(event.target.value)} />
        <button type="submit" disabled={busy}>{t.find}</button>
      </form>
      {members?.length === 0 && <p>{t.empty}</p>}
      {members && members.length > 0 && <div>
        <label>{t.member}
          <select value={memberId} disabled={busy} onChange={event => select(event.target.value)}>
            {members.map(member => <option key={member.id} value={member.id}>
              {member.firstName} {member.lastName}
            </option>)}
          </select>
        </label>
        {editor === 'editor' && <div className="stack">
          {emailOn && <label><input type="checkbox" checked={sendEmail} disabled={busy} onChange={event => setSendEmail(event.target.checked)} /> {t.byEmail}</label>}
          {minors && minors.length > 0 && <fieldset>
            <legend>{t.children}</legend>
            {offered.length === 0 && <p className="muted small">{t.noChildren}</p>}
            {offered.map(minor => <label key={minor.id}>
              <input type="checkbox" checked={guardianOf.includes(minor.id)} disabled={busy || (!guardianOf.includes(minor.id) && guardianOf.length >= 4)}
                onChange={event => setGuardianOf(event.target.checked ? [...guardianOf, minor.id] : guardianOf.filter(id => id !== minor.id))} />
              {' '}{minor.firstName} {minor.lastName}
            </label>)}
            {!showAll && <button type="button" className="link" onClick={() => setShowAll(true)}>{t.showAll}</button>}
            {guardianOf.length > 0 && <label><input type="checkbox" required checked={attested} disabled={busy}
              onChange={event => setAttested(event.target.checked)} /> {t.attest}</label>}
          </fieldset>}
        </div>}
        <button type="button" disabled={busy || !memberId || (guardianOf.length > 0 && !attested)}
          onClick={() => { void act(() => createInvitation(memberId, csrfToken, fetch, options), 'created') }}>{t.create}</button>
        <button type="button" disabled={busy || !memberId}
          onClick={() => { void act(() => revokeInvitation(memberId, csrfToken), 'revoked') }}>{t.revoke}</button>
        <button type="button" disabled={busy || !memberId}
          onClick={() => { void act(() => unlinkAccount(memberId, csrfToken), 'unlinked') }}>{t.unlink}</button>
      </div>}
      {invitation && <p>
        <label>{t.link}
          <input readOnly size={60} value={invitationLink(window.location.origin, invitation.secret)}
            onFocus={event => event.currentTarget.select()} />
        </label>
        {' '}{t.expires} {formatDayTime(invitation.expiresAt, language)}
      </p>}
      {message && <p role="status">{message === 'no_email' ? t.noEmail : message === 'email_off' ? t.emailOff : t[message]}</p>}
      {error && <p role="alert">{t.error}</p>}
      {editor === 'editor' && emailOn && <div className="card pad stack">
        <h3>{t.everyone}</h3>
        <p className="muted small">{t.everyoneHint}</p>
        {everyone === 'ask' && <button type="button" disabled={busy} onClick={() => setEveryone('confirm')}>{t.everyone}</button>}
        {everyone === 'confirm' && <button type="button" className="btn primary" disabled={busy} onClick={() => { void inviteAll() }}>{t.everyoneConfirm}</button>}
        {everyone === 'off' && <p role="status">{t.bulkOff}</p>}
        {typeof everyone === 'object' && <p role="status">{t.bulk.replace('{sent}', String(everyone.sent))
          .replace('{already}', String(everyone.alreadyInvited)).replace('{without}', String(everyone.withoutEmail))}</p>}
      </div>}
    </section>
  )
}

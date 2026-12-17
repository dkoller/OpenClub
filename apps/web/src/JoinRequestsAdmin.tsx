import { useEffect, useState } from 'react'
import { formatDate } from './dates'
import { mailtoHref, telHref } from './contactLinks'
import { fetchMemberDetails } from './memberDetails'
import { formatPhone } from './phone'
import type { Language } from './language'
import { acceptJoinRequest, declineJoinRequest, readJoinRequests, readJoinSettings, setJoinOpen, type Accepted, type JoinRequest, type ParentPreview } from './joinRequests'

const words = {
  de: { parentMember: 'Wird erziehungsberechtigt: {parent}, meldet sich schon an.', parentMemberNoSignIn: 'Wird erziehungsberechtigt: {parent}, noch ohne Anmeldung.', parentSeveral: 'Mehrere Mitglieder haben diese E-Mail-Adresse, darum kann das Kind nicht aufgenommen werden. Ablehnen, oder das Kind unter Mitglieder erfassen und den Elternteil dort verknüpfen.', parentNew: 'Der Elternteil wird als neues Mitglied erfasst.', parentNone: 'Das Gesuch nennt kein Geburtsdatum des Elternteils, darum kann das Kind nicht aufgenommen werden. Ablehnen, oder das Kind unter Mitglieder erfassen und den Elternteil dort verknüpfen.', openInvitationNamed: 'Kind erfasst. {parent} hat schon eine offene Einladung; sie nennt jetzt auch dieses Kind.', linkedNamed: 'Kind erfasst. {parent} meldet sich schon an und ist jetzt erziehungsberechtigt. Nicht der Elternteil? Unter Mitglieder → Erziehungsberechtigte entfernen.', invitedNamed: 'Kind erfasst. {parent} wurde per E-Mail eingeladen und wird mit der Annahme erziehungsberechtigt.', notInvitedNamed: 'Kind erfasst. {parent} ist als Elternteil erfasst, aber nicht eingeladen, weil der Verein keine E-Mails verschickt: unter Mitglieder → Einladungen und Konten die Einladung erstellen und das Kind ankreuzen.', parentRecorded: 'Kind erfasst; der Elternteil wurde gefunden oder erfasst. Bitte unter Mitglieder → Erziehungsberechtigte prüfen.', invitedSelf: 'Mitglied erfasst. Die Einladung ging per E-Mail hinaus.', invitedParent: 'Kind erfasst; der Elternteil wurde per E-Mail eingeladen und wird mit der Annahme erziehungsberechtigt.', parentBirth: 'geboren', attest: 'Mit «Aufnehmen» bestätigst du, dass du die Beziehung zum Kind geprüft hast.', title: 'Aufnahmegesuche', switch: 'Öffentliches Aufnahmeformular eingeschaltet', none: 'Keine offenen Gesuche.', child: 'Kind', parent: 'Elternteil', team: 'Team', accept: 'Aufnehmen', decline: 'Ablehnen', confirm: 'Wirklich ablehnen und löschen', accepted: 'Mitglied angelegt.', noParent: 'Nicht aufgenommen: Der Elternteil ist nicht bekannt. Ablehnen, oder das Kind unter Mitglieder erfassen und den Elternteil dort verknüpfen.', rejected: 'Das Mitglied kann so nicht angelegt werden (z. B. inzwischen volljährig). Bitte von Hand erfassen.', gone: 'Das Gesuch wurde inzwischen erledigt.', failed: 'Nicht gespeichert.', retention: 'Offene Gesuche werden nach 60 Tagen gelöscht.' },
  en: { parentMember: 'Becomes the guardian: {parent}, already signs in.', parentMemberNoSignIn: 'Becomes the guardian: {parent}, no sign-in yet.', parentSeveral: 'Several members have this email address, so the child cannot be accepted. Decline, or add the child under Members and link the parent there.', parentNew: 'The parent will be added as a new member.', parentNone: 'The application has no date of birth for the parent, so the child cannot be accepted. Decline, or add the child under Members and link the parent there.', openInvitationNamed: 'Child created. {parent} already has an open invitation; it now names this child too.', linkedNamed: 'Child created. {parent} already signs in and is now the guardian. Not the parent? Remove them under Members → Guardians.', invitedNamed: 'Child created. {parent} was invited by email and becomes the guardian on accepting.', notInvitedNamed: 'Child created. {parent} is recorded as the parent but not invited, as the club sends no email: under Members → Invitations and accounts, create their invitation and tick the child.', parentRecorded: 'Child created; the parent was found or recorded. Please check under Members → Guardians.', invitedSelf: 'Member created. The invitation went out by email.', invitedParent: 'Child created; the parent was invited by email and becomes the guardian on accepting.', parentBirth: 'born', attest: 'Accepting confirms that you checked the relationship to the child.', title: 'Membership applications', switch: 'Public application form is on', none: 'No open applications.', child: 'Child', parent: 'Parent', team: 'Team', accept: 'Accept', decline: 'Decline', confirm: 'Really decline and delete', accepted: 'Member created.', noParent: 'Not accepted: the parent is not known. Decline, or add the child under Members and link the parent there.', rejected: 'The member cannot be created like this (for example now of age). Please add them by hand.', gone: 'The application was handled meanwhile.', failed: 'Not saved.', retention: 'Open applications are deleted after 60 days.' },
  fr: { parentMember: 'Devient représentant légal : {parent}, se connecte déjà.', parentMemberNoSignIn: 'Devient représentant légal : {parent}, sans connexion pour l’instant.', parentSeveral: 'Plusieurs membres ont cette adresse e-mail, l’enfant ne peut donc pas être accepté. Refusez, ou enregistrez l’enfant sous Membres et liez-y le parent.', parentNew: 'Le parent sera enregistré comme nouveau membre.', parentNone: 'La demande n’indique pas la date de naissance du parent, l’enfant ne peut donc pas être accepté. Refusez, ou enregistrez l’enfant sous Membres et liez-y le parent.', openInvitationNamed: 'Enfant créé. {parent} a déjà une invitation ouverte ; elle nomme maintenant aussi cet enfant.', linkedNamed: 'Enfant créé. {parent} se connecte déjà et est maintenant représentant légal. Ce n’est pas le parent ? Retirez-le sous Membres → Représentants légaux.', invitedNamed: 'Enfant créé. {parent} a été invité par e-mail et devient représentant légal en acceptant.', notInvitedNamed: 'Enfant créé. {parent} est enregistré comme parent mais pas invité, car le club n’envoie pas d’e-mails : sous Membres → Invitations et comptes, créez son invitation et cochez l’enfant.', parentRecorded: 'Enfant créé ; le parent a été trouvé ou enregistré. Veuillez vérifier sous Membres → Représentants légaux.', invitedSelf: 'Membre créé. L’invitation a été envoyée par e-mail.', invitedParent: 'Enfant créé ; le parent a été invité par e-mail et devient représentant légal en acceptant.', parentBirth: 'né·e le', attest: 'En acceptant, vous confirmez avoir vérifié le lien avec l’enfant.', title: 'Demandes d’adhésion', switch: 'Formulaire public activé', none: 'Aucune demande ouverte.', child: 'Enfant', parent: 'Parent', team: 'Équipe', accept: 'Accepter', decline: 'Refuser', confirm: 'Vraiment refuser et supprimer', accepted: 'Membre créé.', noParent: 'Non accepté : le parent n’est pas connu. Refusez, ou enregistrez l’enfant sous Membres et liez-y le parent.', rejected: 'Le membre ne peut pas être créé ainsi (p. ex. devenu majeur). Saisissez-le à la main.', gone: 'La demande a été traitée entre-temps.', failed: 'Non enregistré.', retention: 'Les demandes ouvertes sont supprimées après 60 jours.' },
  it: { parentMember: 'Diventa tutore: {parent}, accede già.', parentMemberNoSignIn: 'Diventa tutore: {parent}, ancora senza accesso.', parentSeveral: 'Più membri hanno questo indirizzo email, quindi il bambino non può essere accettato. Rifiuta, oppure registra il bambino sotto Membri e collega lì il genitore.', parentNew: 'Il genitore sarà registrato come nuovo membro.', parentNone: 'La domanda non indica la data di nascita del genitore, quindi il bambino non può essere accettato. Rifiuta, oppure registra il bambino sotto Membri e collega lì il genitore.', openInvitationNamed: 'Bambino creato. {parent} ha già un invito aperto; ora nomina anche questo bambino.', linkedNamed: 'Bambino creato. {parent} accede già ed è ora tutore. Non è il genitore? Rimuovetelo sotto Membri → Tutori.', invitedNamed: 'Bambino creato. {parent} è stato invitato via email e diventa tutore accettando.', notInvitedNamed: 'Bambino creato. {parent} è registrato come genitore ma non invitato, perché il club non invia email: sotto Membri → Inviti e account crea il suo invito e seleziona il bambino.', parentRecorded: 'Bambino creato; il genitore è stato trovato o registrato. Verifica sotto Membri → Tutori.', invitedSelf: 'Membro creato. L’invito è stato inviato via email.', invitedParent: 'Bambino creato; il genitore è stato invitato via email e diventa rappresentante legale accettando.', parentBirth: 'nato/a il', attest: 'Accettando confermi di aver verificato il legame con il bambino.', title: 'Domande di adesione', switch: 'Modulo pubblico attivo', none: 'Nessuna domanda aperta.', child: 'Figlio/a', parent: 'Genitore', team: 'Squadra', accept: 'Accetta', decline: 'Rifiuta', confirm: 'Rifiutare ed eliminare davvero', accepted: 'Membro creato.', noParent: 'Non accettato: il genitore non è noto. Rifiuta, oppure registra il bambino sotto Membri e collega lì il genitore.', rejected: 'Il membro non può essere creato così (ad es. ora maggiorenne). Inseriscilo a mano.', gone: 'La domanda è stata gestita nel frattempo.', failed: 'Non salvato.', retention: 'Le domande aperte vengono eliminate dopo 60 giorni.' },
} satisfies Record<Language, Record<string, string>>

/** Editors switch the public form and handle applications (OpenAPI 1.22.0); hidden without EDIT_MEMBERS. */
export function JoinRequestsAdmin({ language, csrfToken, onChanged }: { language: Language; csrfToken: string; onChanged: () => void }) {
  const t = words[language]
  const [open, setOpen] = useState<boolean | 'denied' | null>(null)
  const [items, setItems] = useState<JoinRequest[]>([])
  const [revision, setRevision] = useState(0)
  const [busy, setBusy] = useState(false)
  const [confirming, setConfirming] = useState<string | null>(null)
  const [notice, setNotice] = useState<'accepted' | 'invitedSelf' | 'invitedParent' | 'parentRecorded' | 'rejected' | 'noParent' | 'gone' | 'failed' | null>(null)
  // For a child: who became (or will become) the guardian, by name and address, so a wrong match shows at once.
  const [named, setNamed] = useState<string | null>(null)

  useEffect(() => {
    let active = true
    Promise.all([readJoinSettings(), readJoinRequests()]).then(([settings, list]) => {
      if (!active) return
      setOpen(settings === 'denied' || list === 'denied' ? 'denied' : settings)
      if (list !== 'denied') setItems(list)
    }, () => { if (active) setOpen('denied') })
    return () => { active = false }
  }, [revision])

  async function act(action: () => Promise<string | Accepted>, child = false) {
    setBusy(true); setNotice(null); setNamed(null)
    try {
      const outcome = await action()
      // What accepting did (1.45.0): who was invited by email, or whether the parent is the guardian already.
      if (typeof outcome === 'object') {
        setNotice(outcome.invitationEmailed ? (child ? 'invitedParent' : 'invitedSelf') : child && outcome.parentMemberId ? 'parentRecorded' : 'accepted')
        if (child && outcome.parentMemberId) setNamed(await describeParent(outcome.parentMemberId, outcome.invitationEmailed))
        onChanged()
      } else if (outcome === 'ok') { /* the switch */ }
      else if (outcome === 'denied') setOpen('denied')
      else setNotice(outcome as 'rejected' | 'noParent' | 'gone')
    } catch { setNotice('failed') } finally { setBusy(false); setRevision(value => value + 1) }
  }

  function previewText(parent: ParentPreview): string {
    const member = parent.member
    if (parent.status === 'MEMBER' && member) {
      const who = `${member.firstName} ${member.lastName}${member.email ? ` (${member.email})` : ''}`
      return (member.signsIn ? t.parentMember : t.parentMemberNoSignIn).replace('{parent}', who)
    }
    return parent.status === 'SEVERAL' ? t.parentSeveral : parent.status === 'NEW' ? t.parentNew : t.parentNone
  }

  /** The message naming the parent member the child was linked to; null (the general message) if it cannot be read. */
  async function describeParent(memberId: string, emailed: boolean): Promise<string | null> {
    try {
      const parent = await fetchMemberDetails(memberId)
      if (typeof parent === 'string') return null
      const who = `${parent.firstName} ${parent.lastName}${parent.email ? ` (${parent.email})` : ''}`
      const text = parent.hasLinkedLogin ? t.linkedNamed : emailed ? t.invitedNamed
        : parent.invitation?.status === 'OPEN' ? t.openInvitationNamed : t.notInvitedNamed
      return text.replace('{parent}', who)
    } catch { return null }
  }

  if (open === null || open === 'denied') return null
  return (
    <section aria-label={t.title}>
      <h2 className="vh">{t.title}</h2>
      <label><input type="checkbox" checked={open} disabled={busy}
        onChange={event => { void act(() => setJoinOpen(event.target.checked, csrfToken)) }} /> {t.switch}</label>
      {/* One card per application: who and for which team, how to reach them, their message, then the decision. */}
      {items.length === 0 ? <p>{t.none}</p> : <ul className="plain stack">{items.map(item => <li key={item.id} className="card pad stack application">
        <div>
          <h3>{item.firstName} {item.lastName}</h3>
          <p className="muted">{formatDate(item.dateOfBirth)}{item.kind === 'CHILD' ? ` · ${t.child}` : ''}{item.teamName && <> · {t.team}: {item.teamName}</>}</p>
        </div>
        <p>{item.kind === 'CHILD' && <>{t.parent}: {item.parentFirstName} {item.parentLastName}
          {item.parentDateOfBirth && <>, {t.parentBirth} {formatDate(item.parentDateOfBirth)}</>}<br /></>}
          <a href={mailtoHref(item.email)}>{item.email}</a> · <a href={telHref(item.phone)}>{formatPhone(item.phone)}</a></p>
        {item.message && <blockquote>{item.message}</blockquote>}
        {/* 1.47.0: who would become the guardian, before Accept, so a wrong match by email shows in time. */}
        {item.parent && <p><strong>{previewText(item.parent)}</strong></p>}
        {item.kind === 'CHILD' && <p className="muted small">{t.attest}</p>}
        <div className="actions">
          {/* 1.52.0: a child is accepted only with a known parent, so Accept waits for one. */}
          <button type="button" className="btn primary" disabled={busy || item.parent?.status === 'SEVERAL' || item.parent?.status === 'NONE'} onClick={() => { void act(() => acceptJoinRequest(item.id, csrfToken), item.kind === 'CHILD') }}>{t.accept}</button>
          {confirming === item.id
            ? <button type="button" disabled={busy} onClick={() => { setConfirming(null); void act(() => declineJoinRequest(item.id, csrfToken)) }}>{t.confirm}</button>
            : <button type="button" className="danger-quiet" disabled={busy} onClick={() => setConfirming(item.id)}>{t.decline}</button>}
        </div>
      </li>)}</ul>}
      <p className="muted small">{t.retention}</p>
      {notice && <p role={['accepted', 'invitedSelf', 'invitedParent', 'parentRecorded'].includes(notice) ? 'status' : 'alert'}>{named ?? t[notice]}</p>}
    </section>
  )
}

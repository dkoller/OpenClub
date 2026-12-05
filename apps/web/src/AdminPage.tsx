import { useEffect, useState } from 'react'
import { ClubLook } from './ClubLook'
import type { PublicClub } from './publicClub'
import { BackLink } from './BackLink'
import type { Language } from './language'
import type { Access } from './access'
import { routeHash, type AdminSection, type MemberPart } from './routes'
import { readJoinRequests } from './joinRequests'
import { formatFrancs, readPeriods, type FeePeriod } from './fees'
import { MemberAdmin } from './MemberAdmin'
import { ArchivedMembers } from './ArchivedMembers'
import { GuardianAdmin } from './GuardianAdmin'
import { InvitationAdmin } from './InvitationAdmin'
import { MemberListTransfer } from './MemberListTransfer'
import { JoinRequestsAdmin } from './JoinRequestsAdmin'
import { FeeAdmin } from './FeeAdmin'
import { HelperDutyAdmin } from './HelperDuty'
import { GrantAdmin } from './GrantAdmin'
import { RoleAdmin } from './RoleAdmin'
import { ClubSettings } from './ClubSettings'
import { fill } from './EventBits'
import { PublicMembers } from './PublicMembers'
import { readUnfilled, type UnfilledShift } from './shifts'
import { describeShift, helperWords } from './HelpersMissing'
import { VenueAdmin } from './VenuesPage'
import { formatDate } from './dates'
import { dismissEmailFailure, readEmailFailures, type EmailFailure } from './emailFailures'

const words = {
  de: { overdue: 'Überfällig', mail: 'E-Mail', mailTitle: 'E-Mail an {name} nicht zugestellt', mailDetail: '«{subject}», aufgegeben am {date}. Bitte die Adresse prüfen.', fixAddress: 'Adresse prüfen', dismiss: 'Ausblenden', dismissFailed: 'Ausblenden war nicht möglich.', venues: 'Plätze und Hallen', nav: 'Verwaltung', overview: 'Überblick', waiting: 'Wartet auf dich', members: 'Mitglieder', 'join-requests': 'Aufnahmegesuche', fees: 'Beiträge', permissions: 'Berechtigungen', settings: 'Einstellungen', nothing: 'Im Moment wartet nichts auf dich.', requests: '{n} Aufnahmegesuche', requestsOne: '1 Aufnahmegesuch', since: 'Älteste vom {date}', openFees: '{period}: {n} Beiträge offen', amount: '{amount} von {total} offen, fällig am {date}', view: 'Ansehen', toTeam: 'Zum Team', loading: 'Wird geladen…', error: 'Nicht alles konnte geladen werden.' },
  en: { overdue: 'Overdue', mail: 'Email', mailTitle: 'Email to {name} not delivered', mailDetail: '“{subject}”, given up on {date}. Please check the address.', fixAddress: 'Check address', dismiss: 'Dismiss', dismissFailed: 'Could not dismiss it.', venues: 'Fields and halls', nav: 'Administration', overview: 'Overview', waiting: 'Waiting for you', members: 'Members', 'join-requests': 'Join requests', fees: 'Fees', permissions: 'Permissions', settings: 'Settings', nothing: 'Nothing is waiting for you right now.', requests: '{n} join requests', requestsOne: '1 join request', since: 'Oldest from {date}', openFees: '{period}: {n} fees open', amount: '{amount} of {total} open, due {date}', view: 'View', toTeam: 'Open team', loading: 'Loading…', error: 'Not everything could be loaded.' },
  fr: { overdue: 'En retard', mail: 'E-mail', mailTitle: 'E-mail à {name} non distribué', mailDetail: '« {subject} », abandonné le {date}. Veuillez vérifier l’adresse.', fixAddress: 'Vérifier l’adresse', dismiss: 'Masquer', dismissFailed: 'Impossible de le masquer.', venues: 'Terrains et salles', nav: 'Administration', overview: 'Aperçu', waiting: 'En attente', members: 'Membres', 'join-requests': 'Demandes d’adhésion', fees: 'Cotisations', permissions: 'Autorisations', settings: 'Réglages', nothing: 'Rien ne vous attend pour le moment.', requests: '{n} demandes d’adhésion', requestsOne: '1 demande d’adhésion', since: 'La plus ancienne du {date}', openFees: '{period} : {n} cotisations ouvertes', amount: '{amount} sur {total} ouverts, échéance le {date}', view: 'Voir', toTeam: 'Vers l’équipe', loading: 'Chargement…', error: 'Tout n’a pas pu être chargé.' },
  it: { overdue: 'Scaduto', mail: 'Email', mailTitle: 'Email a {name} non recapitata', mailDetail: '«{subject}», abbandonata il {date}. Verifica l’indirizzo.', fixAddress: 'Verifica indirizzo', dismiss: 'Nascondi', dismissFailed: 'Non è stato possibile nasconderla.', venues: 'Campi e palestre', nav: 'Amministrazione', overview: 'Panoramica', waiting: 'In attesa', members: 'Membri', 'join-requests': 'Richieste di adesione', fees: 'Quote', permissions: 'Autorizzazioni', settings: 'Impostazioni', nothing: 'Al momento non c’è niente in attesa.', requests: '{n} richieste di adesione', requestsOne: '1 richiesta di adesione', since: 'La più vecchia del {date}', openFees: '{period}: {n} quote aperte', amount: '{amount} su {total} aperti, scadenza {date}', view: 'Vedi', toTeam: 'Alla squadra', loading: 'Caricamento…', error: 'Non è stato possibile caricare tutto.' },
} satisfies Record<Language, Record<string, string>>

const partWords = {
  de: { more: 'Weitere Aufgaben', back: 'Mitglieder', invitations: 'Einladungen und Konten', guardians: 'Erziehungsberechtigte', roles: 'Rollen im Verein', transfer: 'Excel-Import und -Export', archived: 'Archiv', public: 'Öffentliche Mitgliederliste' },
  en: { more: 'More tasks', back: 'Members', invitations: 'Invitations and accounts', guardians: 'Guardians', roles: 'Club roles', transfer: 'Excel import and export', archived: 'Archive', public: 'Public member list' },
  fr: { more: 'Autres tâches', back: 'Membres', invitations: 'Invitations et comptes', guardians: 'Représentants légaux', roles: 'Rôles dans le club', transfer: 'Import et export Excel', archived: 'Archives', public: 'Liste publique des membres' },
  it: { more: 'Altre attività', back: 'Membri', invitations: 'Inviti e account', guardians: 'Tutori', roles: 'Ruoli nel club', transfer: 'Importazione ed esportazione Excel', archived: 'Archivio', public: 'Elenco pubblico dei membri' },
} satisfies Record<Language, Record<string, string>>

/** The member tasks this person may use, each on its own page. */
export function memberParts(access: Access): MemberPart[] {
  return [
    ...(access.editor ? ['invitations' as const, 'guardians' as const] : []),
    ...(access.permissions ? ['roles' as const] : []),
    ...(access.editor ? ['transfer' as const, 'archived' as const] : []),
    'public',
  ]
}

/** The sections this person may use, in sidebar order. */
function adminSections(access: Access): AdminSection[] {
  return [
    'overview',
    ...(access.editor || access.directory || access.permissions ? ['members' as const] : []),
    ...(access.editor ? ['join-requests' as const] : []),
    ...(access.fees ? ['fees' as const] : []),
    ...(access.venues ? ['venues' as const] : []),
    ...(access.permissions ? ['permissions' as const, 'settings' as const] : []),
  ]
}

const swissDate = (date: string) => date.slice(8, 10) + '.' + date.slice(5, 7) + '.' + date.slice(0, 4)

function Overview({ language, access, csrfToken }: { language: Language; access: Access; csrfToken: string }) {
  const t = words[language]
  const [requests, setRequests] = useState<{ count: number; oldest: string | null } | null>(null)
  const [periods, setPeriods] = useState<FeePeriod[]>([])
  const [shifts, setShifts] = useState<UnfilledShift[]>([])
  const [failures, setFailures] = useState<EmailFailure[]>([])
  const [state, setState] = useState<'loading' | 'ready' | 'error'>('loading')
  const [dismissError, setDismissError] = useState(false)
  useEffect(() => {
    let active = true
    void Promise.all([
      access.editor ? readJoinRequests() : Promise.resolve('denied' as const),
      access.fees ? readPeriods() : Promise.resolve('denied' as const),
      access.teams ? readUnfilled() : Promise.resolve('denied' as const),
      access.editor ? readEmailFailures() : Promise.resolve('denied' as const),
    ]).then(([joins, fees, unfilled, mails]) => {
      if (!active) return
      setRequests(joins === 'denied' ? null : { count: joins.length, oldest: joins[0]?.createdAt.slice(0, 10) ?? null })
      setPeriods(fees === 'denied' ? [] : fees.filter(period => period.paid < period.members))
      setShifts(unfilled === 'denied' ? [] : unfilled.items)
      setFailures(mails === 'denied' ? [] : mails)
      setState('ready')
    }).catch(() => { if (active) setState('error') })
    return () => { active = false }
  }, [access.editor, access.fees, access.teams])
  async function dismiss(id: string) {
    setDismissError(false)
    const outcome = await dismissEmailFailure(id, csrfToken).catch(() => 'failed' as const)
    if (outcome === 'ok') setFailures(current => current.filter(failure => failure.id !== id))
    else setDismissError(true)
  }
  // A tag only where it adds to the title (helpers missing, an overdue fee period), not a repeat of it (design critique
  // 2026-12-05).
  const today = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Zurich' })
  const items: { key: string; title: string; detail: string; tag?: string; href: string; action: string; dismiss?: () => void }[] = [
    ...(requests && requests.count > 0 ? [{ key: 'join', title: requests.count === 1 ? t.requestsOne : fill(t.requests, { n: requests.count }),
      detail: requests.oldest ? fill(t.since, { date: swissDate(requests.oldest) }) : '',
      href: routeHash({ page: 'admin', section: 'join-requests' }), action: t.view }] : []),
    ...shifts.map(shift => ({ key: shift.id, ...describeShift(shift, language), tag: helperWords[language].title,
      href: routeHash({ page: 'team' }), action: t.toTeam })),
    ...periods.map(period => ({ key: period.id, title: fill(t.openFees, { period: period.name, n: period.members - period.paid }),
      detail: fill(t.amount, { amount: formatFrancs(period.totalCents - period.paidCents, language), total: formatFrancs(period.totalCents, language), date: swissDate(period.dueDate) }),
      tag: period.dueDate < today ? t.overdue : undefined, href: routeHash({ page: 'admin', section: 'fees' }), action: t.view })),
    // Undelivered emails (1.43.0): the address is fixed in the member list; the message itself is not sent again.
    ...failures.map(failure => ({ key: failure.id, title: fill(t.mailTitle, { name: `${failure.firstName} ${failure.lastName}` }),
      detail: fill(t.mailDetail, { subject: failure.subject, date: formatDate(failure.failedAt) }),
      href: routeHash({ page: 'admin', section: 'members', memberId: failure.memberId }), action: t.fixAddress, dismiss: () => { void dismiss(failure.id) } })),
  ]
  return <section aria-labelledby="waiting" className="stack">
    {/* The tab says "Overview", the heading what it holds, so they do not repeat (design critique 2026-12-05). */}
    <h1 id="waiting">{t.waiting}</h1>
    {state === 'loading' && <p role="status">{t.loading}</p>}
    {state === 'error' && <p role="alert">{t.error}</p>}
    {state === 'ready' && items.length === 0 && <p className="muted">{t.nothing}</p>}
    {items.map(item => <article key={item.key} className="card pad todo" aria-label={item.title}>
      <div>{item.tag && <span className="open">{item.tag}</span>}<h2>{item.title}</h2><p className="muted">{item.detail}</p></div>
      <div className="actions">
        <a className="btn primary" href={item.href}>{item.action}</a>
        {item.dismiss && <button type="button" className="btn" onClick={item.dismiss}>{t.dismiss}</button>}
      </div>
    </article>)}
    {dismissError && <p role="alert">{t.dismissFailed}</p>}
  </section>
}

export type ClubState = { clubName: string; genderRequiredForPlayers: boolean; adultAgeYears: number }

/** Club administration: a sidebar of the sections this person may use, one section at a time. */
export function AdminPage({ section, part, memberId, language, csrfToken, access, club, onClubChanged, onDirectoryChanged, revision, look, onLookChanged }: {
  section: AdminSection; part?: MemberPart; memberId?: string; language: Language; csrfToken: string; access: Access; club: ClubState
  onClubChanged: (change: Partial<ClubState>) => void; onDirectoryChanged: () => void; revision: number
  look: PublicClub | null; onLookChanged: () => void
}) {
  const t = words[language]
  const sections = adminSections(access)
  const current = sections.includes(section) ? section : 'overview'
  const p = partWords[language]
  const parts = memberParts(access)
  const task = part && parts.includes(part) ? part : undefined
  // On a phone the sections are one row that scrolls sideways: keep the open one in view (no effect on a laptop).
  useEffect(() => {
    document.querySelector('.admin-nav a[aria-current="page"]')?.scrollIntoView?.({ block: 'nearest', inline: 'center' })
  }, [current])
  return <div className="admin">
    <nav aria-label={t.nav} className="admin-nav"><ul>
      {sections.map(item => <li key={item}><a href={routeHash({ page: 'admin', section: item })}
        aria-current={item === current ? 'page' : undefined}>{t[item]}</a></li>)}
    </ul></nav>
    <div className="admin-main">
      {current === 'overview' && <Overview language={language} access={access} csrfToken={csrfToken} />}
      {current === 'members' && !task && <>
        <h1>{t.members}</h1>
        <nav aria-label={p.more}><ul className="chips plain">{parts.map(item => <li key={item}>
          <a className="btn chip" href={routeHash({ page: 'admin', section: 'members', part: item })}>{p[item]}</a></li>)}</ul></nav>
        <MemberAdmin language={language} csrfToken={csrfToken} genderRequiredForPlayers={club.genderRequiredForPlayers}
          adultAgeYears={club.adultAgeYears} onChanged={onDirectoryChanged}
          // Only an editor's read is not a contact read: a link must not make a coach's browser log one (security review
          // 2026-12-03). Others see the plain list.
          focus={access.editor ? memberId : undefined} />
      </>}
      {current === 'members' && task && <>
        <BackLink href={routeHash({ page: 'admin', section: 'members' })} label={p.back} />
        <h1>{p[task]}</h1>
        {task === 'invitations' && <InvitationAdmin language={language} csrfToken={csrfToken} />}
        {task === 'guardians' && <GuardianAdmin language={language} csrfToken={csrfToken} />}
        {task === 'roles' && <RoleAdmin language={language} csrfToken={csrfToken} />}
        {task === 'transfer' && <MemberListTransfer language={language} csrfToken={csrfToken} />}
        {task === 'archived' && <ArchivedMembers language={language} csrfToken={csrfToken} revision={revision} onChanged={onDirectoryChanged} />}
        {task === 'public' && <PublicMembers language={language} revision={revision} />}
      </>}
      {current === 'join-requests' && <><h1>{t['join-requests']}</h1>
        <JoinRequestsAdmin language={language} csrfToken={csrfToken} onChanged={onDirectoryChanged} /></>}
      {current === 'fees' && <div className="stack"><h1>{t.fees}</h1><FeeAdmin language={language} csrfToken={csrfToken} />
        <HelperDutyAdmin language={language} csrfToken={csrfToken} /></div>}
      {current === 'venues' && <><h1>{t.venues}</h1><VenueAdmin language={language} csrfToken={csrfToken} /></>}
      {current === 'permissions' && <><h1>{t.permissions}</h1><GrantAdmin language={language} csrfToken={csrfToken} /></>}
      {current === 'settings' && <><h1>{t.settings}</h1>
        <ClubSettings key={csrfToken} language={language} name={club.clubName} csrfToken={csrfToken}
          genderRequiredForPlayers={club.genderRequiredForPlayers} adultAgeYears={club.adultAgeYears}
          onPolicyChanged={required => onClubChanged({ genderRequiredForPlayers: required })}
          onAdultAgeChanged={years => onClubChanged({ adultAgeYears: years })}
          onChanged={name => onClubChanged({ clubName: name })} />
        <ClubLook language={language} csrfToken={csrfToken} look={look} onChanged={onLookChanged} /></>}
    </div>
  </div>
}

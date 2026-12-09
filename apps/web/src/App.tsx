import { lazy, Suspense, useEffect, useRef, useState } from 'react'
import { loadClubAccess, signOut, type ClubAccess } from './auth'
import { forgetPushOnSignOut } from './push'
import { logoUrl, readPublicClub, type PublicClub } from './publicClub'
import { applyColour, applyStyle } from './clubLook'
import { LanguageChoice } from './LanguageChoice'
import { TabIcon } from './TabIcon'
import { readPreferredLanguage, type Language } from './language'
import { loadAccess, hasAdmin, noAccess, type Access } from './access'
import { SIGNED_OUT, UPDATE_AVAILABLE } from './network'
import { parseRoute, routeHash, tabOf, type Route } from './routes'
import { fetchMyProfile } from './myProfile'
import { PublicMembers } from './PublicMembers'
import { JoinForm } from './JoinForm'
import { AcceptInvitation } from './AcceptInvitation'
import { StartPage } from './StartPage'
import { SchedulePage } from './SchedulePage'
import { EventPage } from './EventPage'
import { FamilyPage } from './FamilyPage'
import type { ClubState } from './AdminPage'
import { ErrorBoundary } from './ErrorBoundary'
import { secretFromHash } from './invitations'

const translations = {
  de: { loadingPage: 'Seite wird geladen…', ended: 'Deine Anmeldung ist abgelaufen. Bitte melde dich neu an.', update: 'Eine neue Version ist da.', reload: 'Neu laden', loading: 'Anmeldung wird geprüft…', signedOut: 'Bitte anmelden.', notMember: 'Für dieses Konto besteht noch keine Vereinsmitgliedschaft.', ready: 'Angemeldet und für diesen Verein berechtigt.', unavailable: 'Dienst momentan nicht verfügbar.', retry: 'Erneut versuchen', login: 'Anmelden', logout: 'Abmelden', loggingOut: 'Abmeldung läuft…', error: 'Abmelden fehlgeschlagen.', language: 'Sprache', heading: 'Mitgliederbereich', intro: 'Termine, Antworten und Fahrten für Mitglieder und Eltern.', start: 'Start', schedule: 'Termine', family: 'Familie', team: 'Team', admin: 'Verwaltung', main: 'Hauptnavigation' },
  en: { loadingPage: 'Loading page…', ended: 'Your sign-in has expired. Please sign in again.', update: 'A new version is available.', reload: 'Reload', loading: 'Checking sign-in…', signedOut: 'Please sign in.', notMember: 'This account is not yet a club member.', ready: 'Signed in and authorized for this club.', unavailable: 'Service temporarily unavailable.', retry: 'Try again', login: 'Sign in', logout: 'Sign out', loggingOut: 'Signing out…', error: 'Could not sign out.', language: 'Language', heading: 'Members area', intro: 'Events, answers and rides for members and parents.', start: 'Start', schedule: 'Schedule', family: 'Family', team: 'Team', admin: 'Administration', main: 'Main navigation' },
  fr: { loadingPage: 'Chargement de la page…', ended: 'Votre connexion a expiré. Veuillez vous reconnecter.', update: 'Une nouvelle version est disponible.', reload: 'Recharger', loading: 'Vérification de connexion…', signedOut: 'Veuillez vous connecter.', notMember: 'Ce compte ne fait pas encore partie du club.', ready: 'Connecté et autorisé pour ce club.', unavailable: 'Service temporairement indisponible.', retry: 'Réessayer', login: 'Se connecter', logout: 'Se déconnecter', loggingOut: 'Déconnexion en cours…', error: 'Déconnexion impossible.', language: 'Langue', heading: 'Espace membres', intro: 'Événements, réponses et covoiturage pour membres et parents.', start: 'Accueil', schedule: 'Agenda', family: 'Famille', team: 'Équipe', admin: 'Administration', main: 'Navigation principale' },
  it: { loadingPage: 'Caricamento della pagina…', ended: 'L’accesso è scaduto. Effettua di nuovo l’accesso.', update: 'È disponibile una nuova versione.', reload: 'Ricarica', loading: 'Verifica accesso…', signedOut: 'Effettua l’accesso.', notMember: 'Questo account non è ancora membro del club.', ready: 'Accesso effettuato e autorizzato per questo club.', unavailable: 'Servizio temporaneamente non disponibile.', retry: 'Riprova', login: 'Accedi', logout: 'Esci', loggingOut: 'Disconnessione…', error: 'Impossibile disconnettersi.', language: 'Lingua', heading: 'Area membri', intro: 'Eventi, risposte e passaggi per membri e genitori.', start: 'Inizio', schedule: 'Calendario', family: 'Famiglia', team: 'Squadra', admin: 'Amministrazione', main: 'Navigazione principale' },
} satisfies Record<Language, Record<string, string>>

type Tab = ReturnType<typeof tabOf>

// Pages most members never open load on first use, so a parent's phone downloads only the member pages (review
// 2026-11-29). Vite puts each into its own file; a missing file after an update shows the ErrorBoundary.
const AdminPage = lazy(() => import('./AdminPage').then(module => ({ default: module.AdminPage })))
const TeamPage = lazy(() => import('./TeamPage').then(module => ({ default: module.TeamPage })))
const TeamDirectory = lazy(() => import('./TeamDirectory').then(module => ({ default: module.TeamDirectory })))
const HelpersMissing = lazy(() => import('./HelpersMissing').then(module => ({ default: module.HelpersMissing })))
const CoachOverview = lazy(() => import('./CoachPages').then(module => ({ default: module.CoachOverview })))
const CoachEventPage = lazy(() => import('./CoachPages').then(module => ({ default: module.CoachEventPage })))
const VenuesPage = lazy(() => import('./VenuesPage').then(module => ({ default: module.VenuesPage })))

/**
 * The app shell: a header with the club's name, language and sign-out, navigation by task (Start, Schedule, Family,
 * and Team or Administration only for people who can use them), and one page at a time. Each page loads its own data.
 */
export function App() {
  const [language, setLanguage] = useState<Language>(readPreferredLanguage)
  const [access, setAccess] = useState<ClubAccess | null>(null)
  const [rights, setRights] = useState<Access | null>(null)
  const [self, setSelf] = useState<string | null>(null)
  const [publicName, setPublicName] = useState<string | null>(null)
  const [route, setRoute] = useState<Route>(() => parseRoute(window.location.hash))
  const [error, setError] = useState(false)
  const [loggingOut, setLoggingOut] = useState(false)
  const [directoryRevision, setDirectoryRevision] = useState(0)
  // An invitation link carries its secret in the fragment; keep it for the sign-in round trip, then drop it from the URL.
  const [invite] = useState(() => {
    const secret = secretFromHash(window.location.hash)
    try {
      if (secret) window.sessionStorage.setItem('openclub.invite', secret)
      return secret ?? window.sessionStorage.getItem('openclub.invite') ?? ''
    } catch { return secret ?? '' }
  })
  const words = translations[language]

  useEffect(() => {
    let active = true
    void loadClubAccess().then(result => { if (active) setAccess(result) })
    return () => { active = false }
  }, [])

  // An API call found the session ended (network.ts): back to the sign-in, saying why. A newer deployed version: offer
  // a reload, since this tab's code may no longer read the server's answers.
  const [ended, setEnded] = useState(false)
  const [update, setUpdate] = useState(false)
  // Only a session that was there can end: while signed out, a 401 (push status, an old link) changes nothing.
  const signedIn = useRef(false)
  signedIn.current = !loggingOut && (access?.state === 'ready' || access?.state === 'not-member')
  useEffect(() => {
    const signedOut = () => {
      if (!signedIn.current) return
      setEnded(true); setAccess({ state: 'signed-out' })
    }
    const newer = () => setUpdate(true)
    window.addEventListener(SIGNED_OUT, signedOut)
    window.addEventListener(UPDATE_AVAILABLE, newer)
    return () => { window.removeEventListener(SIGNED_OUT, signedOut); window.removeEventListener(UPDATE_AVAILABLE, newer) }
  }, [])

  const ready = access?.state === 'ready'
  useEffect(() => {
    if (!ready) { setRights(null); setSelf(null); return }
    let active = true
    void loadAccess().then(result => { if (active) setRights(result) })
    fetchMyProfile().then(result => { if (active) setSelf(result === 'denied' ? null : result.profile.id) })
      .catch(() => { if (active) setSelf(null) })
    return () => { active = false }
  }, [ready])

  useEffect(() => {
    if (secretFromHash(window.location.hash)) window.history.replaceState(null, '', window.location.pathname + window.location.search)
    const follow = () => { setRoute(parseRoute(window.location.hash)); window.scrollTo(0, 0) }
    window.addEventListener('hashchange', follow)
    return () => window.removeEventListener('hashchange', follow)
  }, [])

  useEffect(() => {
    document.documentElement.lang = language
    try {
      window.localStorage.setItem('openclub.language', language)
    } catch {
      // Browsers may disable storage; the selector still works for this visit.
    }
  }, [language])

  // The club's public name (OpenAPI 1.35.0; the header before sign-in) and, for everyone, its colour and logo (1.48.0).
  // Read once, and again after an administrator changes the colour or logo.
  const [look, setLook] = useState<PublicClub | null>(null)
  const [lookRevision, setLookRevision] = useState(0)
  useEffect(() => {
    let active = true
    readPublicClub().then(club => {
      if (!active) return
      setLook(club); setPublicName(club?.name ?? null); applyColour(club?.brandColor ?? null, club?.accentColor ?? null)
      applyStyle(club?.headingStyle ?? 'standard', club?.buttonShape ?? 'standard')
    }).catch(() => {})
    return () => { active = false }
  }, [lookRevision])

  useEffect(() => {
    const club = access?.state === 'ready' ? access.clubName : publicName ?? words.heading
    const page = route.page === 'event' ? words.schedule : words[tabOf(route)]
    document.title = route.page === 'start' ? club : `${page} · ${club}`
  }, [access, route, words, publicName])

  async function retryAccess() {
    setError(false)
    setAccess(null)
    setAccess(await loadClubAccess())
  }

  async function logout() {
    if (loggingOut || (access?.state !== 'ready' && access?.state !== 'not-member')) return
    setLoggingOut(true)
    setError(false)
    await forgetPushOnSignOut(access.csrfToken)
    if (await signOut(access.csrfToken)) { setAccess({ state: 'signed-out' }); window.location.hash = '' }
    else setError(true)
    setLoggingOut(false)
  }

  const message = !access ? words.loading
    : access.state === 'signed-out' ? (ended ? words.ended : words.signedOut)
    : access.state === 'not-member' ? words.notMember
    : access.state === 'ready' ? words.ready : words.unavailable

  const can = rights ?? noAccess
  const tabs: Tab[] = ['start', 'schedule', 'family', ...(can.teams ? ['team' as const] : []), ...(hasAdmin(can) ? ['admin' as const] : [])]
  // Team and Administration wait for the rights check; a page the person cannot use (an old link) falls back to Start.
  const waiting = rights === null && (route.page === 'team' || route.page === 'team-event' || route.page === 'admin')
  const shown: Route = tabs.includes(tabOf(route)) || waiting ? route : { page: 'start' }
  const updateClub = (change: Partial<ClubState>) => setAccess(current => current?.state === 'ready' ? { ...current, ...change } : current)

  return (
    <div className={ready ? 'app signed-in' : 'app'}>
      <header className="top">
        {look?.logoVersion && <img className="logo" src={logoUrl(look.logoVersion)} alt="" />}
        {ready ? <a className="club" href={routeHash({ page: 'start' })}>{access.clubName}</a> : <span className="club">{publicName ?? words.heading}</span>}
        <LanguageChoice language={language} label={words.language} onChange={setLanguage} compact />
        {(access?.state === 'ready' || access?.state === 'not-member') && <button type="button" className="btn" disabled={loggingOut}
          onClick={() => { void logout() }}>{loggingOut ? words.loggingOut : words.logout}</button>}
      </header>
      {update && <p className="update-banner" role="status">{words.update}{' '}
        <button type="button" className="btn" onClick={() => window.location.reload()}>{words.reload}</button></p>}
      {ready && <nav aria-label={words.main} className="tabs"><ul>
        {tabs.map(tab => <li key={tab}><a href={routeHash(tab === 'admin' ? { page: 'admin', section: 'overview' } : { page: tab } as Route)}
          aria-current={tabOf(shown) === tab ? 'page' : undefined}><TabIcon tab={tab} />{words[tab]}</a></li>)}
      </ul></nav>}
      <main className="page">
        <ErrorBoundary language={language} resetKey={window.location.hash}>
        <Suspense fallback={<p className="muted">{words.loadingPage}</p>}>
        {/* Signed out, the heading and the Sign in button already say it; the line stays for screen readers. */}
        <p role="status" className={ready || access?.state === 'signed-out' ? 'vh' : 'status'}>{message}</p>
        {error && <p role="alert">{words.error}</p>}
        {access?.state === 'unavailable' && <button type="button" className="btn" onClick={() => { void retryAccess() }}>{words.retry}</button>}
        {access?.state === 'signed-out' && <>
          <section className="card hero">
            <h1>{words.heading}</h1>
            <p className="muted">{words.intro}</p>
            <a className="btn primary big" href="/api/v1/auth/login">{words.login}</a>
          </section>
          <JoinForm language={language} />
          <PublicMembers language={language} revision={directoryRevision} collapsed />
        </>}
        {access?.state === 'not-member' && <AcceptInvitation language={language} csrfToken={access.csrfToken} initial={invite}
          onAccepted={() => { try { window.sessionStorage.removeItem('openclub.invite') } catch { /* storage may be disabled */ } void retryAccess() }} />}
        {access?.state === 'not-member' && !invite && <JoinForm language={language} />}
        {ready && shown.page === 'start' && <StartPage language={language} csrfToken={access.csrfToken} self={self} />}
        {ready && shown.page === 'schedule' && <SchedulePage language={language} csrfToken={access.csrfToken} self={self} />}
        {ready && shown.page === 'venues' && <VenuesPage language={language} />}
        {ready && shown.page === 'event' && <EventPage key={shown.eventId} eventId={shown.eventId} language={language} csrfToken={access.csrfToken} self={self} />}
        {ready && shown.page === 'family' && <FamilyPage key={shown.section ?? 'overview'} section={shown.section}
          language={language} csrfToken={access.csrfToken} self={self} onLanguage={setLanguage} />}
        {ready && waiting && <p role="status">{words.loading}</p>}
        {ready && !waiting && shown.page === 'team' && !shown.teamId && <><h1>{words.team}</h1><CoachOverview language={language} /><HelpersMissing language={language} /><TeamDirectory language={language} csrfToken={access.csrfToken} /></>}
        {ready && !waiting && shown.page === 'team' && shown.teamId && <TeamPage key={shown.teamId + (shown.section ?? '')} teamId={shown.teamId}
          section={shown.section} language={language} csrfToken={access.csrfToken} />}
        {ready && !waiting && shown.page === 'team-event' && <CoachEventPage key={shown.eventId} teamId={shown.teamId} eventId={shown.eventId}
          language={language} csrfToken={access.csrfToken} self={self} />}
        {ready && !waiting && shown.page === 'admin' && <AdminPage key={shown.memberId ?? ''} section={shown.section} part={shown.part} memberId={shown.memberId} language={language} csrfToken={access.csrfToken}
          access={can} club={access} onClubChanged={updateClub} revision={directoryRevision}
          look={look} onLookChanged={() => setLookRevision(value => value + 1)}
          onDirectoryChanged={() => setDirectoryRevision(value => value + 1)} />}
        </Suspense>
        </ErrorBoundary>
      </main>
    </div>
  )
}

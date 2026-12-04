import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import type { Language } from './language'
import { fetchMemberPage, type Member } from './members'
import { assignInBulk, changeAssignment, readRoster, readTeams, readWholeRoster, type BulkAssignment, type Team } from './teams'
import { Reveal } from './Reveal'
import { readTeamEvents } from './events'
import { MemberDetailsView } from './MemberDetailsView'

const words = {
  de: { notAllowed: 'Nicht erlaubt. Du kannst Mitglieder ohne Team oder aus einem Team hinzufügen, das du verwaltest; alle anderen fügt die Vereinsverwaltung hinzu.', takeOver: 'Aus anderem Team übernehmen', fromTeam: 'Team', choose: 'Team wählen', move: 'Verschieben (sie verlassen das andere Team)', addBoth: 'Hinzufügen (sie bleiben auch im anderen Team)', takeOverButton: '{n} übernehmen', tookOver: '{added} neu im Team, {already} waren schon dabei, {removed} aus dem anderen Team entfernt.', moveDenied: 'Zum Verschieben musst du beide Teams verwalten; «Hinzufügen» geht.', noOther: 'Kein anderes Team sichtbar.', addTitle: 'Mitglied hinzufügen', roster: 'Teammitglieder', search: 'Mitglied suchen', find: 'Suchen', add: 'Zuweisen', remove: 'Aus dem Team entfernen', empty: 'Keine Zuweisungen.', more: 'Weitere Mitglieder', error: 'Teamzuweisung fehlgeschlagen.', retry: 'Erneut versuchen', loading: 'Teammitglieder werden geladen…', denied: 'Die Mitglieder dieses Teams sind für dich nicht sichtbar.' },
  en: { notAllowed: 'Not allowed. You can add members who are in no team or in a team you run; the club administration adds anyone else.', takeOver: 'Take over from another team', fromTeam: 'Team', choose: 'Choose a team', move: 'Move (they leave the other team)', addBoth: 'Add (they stay in the other team too)', takeOverButton: 'Take over {n}', tookOver: '{added} added, {already} already in the team, {removed} removed from the other team.', moveDenied: 'Moving needs you to manage both teams; “Add” works.', noOther: 'No other team visible.', addTitle: 'Add a member', roster: 'Team members', search: 'Find member', find: 'Search', add: 'Assign', remove: 'Remove from team', empty: 'No assignments.', more: 'More members', error: 'Team assignment failed.', retry: 'Try again', loading: 'Loading team members…', denied: 'You cannot see the members of this team.' },
  fr: { notAllowed: 'Non autorisé. Vous pouvez ajouter des membres sans équipe ou d’une équipe que vous gérez ; l’administration du club ajoute les autres.', takeOver: 'Reprendre d’une autre équipe', fromTeam: 'Équipe', choose: 'Choisir une équipe', move: 'Déplacer (ils quittent l’autre équipe)', addBoth: 'Ajouter (ils restent aussi dans l’autre équipe)', takeOverButton: 'Reprendre {n}', tookOver: '{added} ajoutés, {already} déjà dans l’équipe, {removed} retirés de l’autre équipe.', moveDenied: 'Pour déplacer, vous devez gérer les deux équipes ; « Ajouter » fonctionne.', noOther: 'Aucune autre équipe visible.', addTitle: 'Ajouter un membre', roster: 'Membres de l’équipe', search: 'Chercher un membre', find: 'Chercher', add: 'Affecter', remove: 'Retirer de l’équipe', empty: 'Aucune affectation.', more: 'Plus de membres', error: 'Affectation impossible.', retry: 'Réessayer', loading: 'Chargement des membres…', denied: 'Vous ne voyez pas les membres de cette équipe.' },
  it: { notAllowed: 'Non consentito. Puoi aggiungere membri senza squadra o di una squadra che gestisci; gli altri li aggiunge l’amministrazione del club.', takeOver: 'Riprendi da un’altra squadra', fromTeam: 'Squadra', choose: 'Scegli una squadra', move: 'Spostare (lasciano l’altra squadra)', addBoth: 'Aggiungere (restano anche nell’altra squadra)', takeOverButton: 'Riprendi {n}', tookOver: '{added} aggiunti, {already} già in squadra, {removed} tolti dall’altra squadra.', moveDenied: 'Per spostare devi gestire entrambe le squadre; «Aggiungere» funziona.', noOther: 'Nessun’altra squadra visibile.', addTitle: 'Aggiungi un membro', roster: 'Membri della squadra', search: 'Cerca membro', find: 'Cerca', add: 'Assegna', remove: 'Rimuovi dalla squadra', empty: 'Nessuna assegnazione.', more: 'Altri membri', error: 'Assegnazione non riuscita.', retry: 'Riprova', loading: 'Caricamento membri…', denied: 'Non puoi vedere i membri di questa squadra.' },
} satisfies Record<Language, Record<string, string>>

export function TeamMembers({ teamId, language, csrfToken, onChanged }: {
  teamId: string
  language: Language
  csrfToken: string
  onChanged: () => void
}) {
  const t = words[language]
  const [members, setMembers] = useState<Member[] | null>(null)
  const [cursor, setCursor] = useState<string | undefined>()
  const [candidates, setCandidates] = useState<Member[]>([])
  const [search, setSearch] = useState('')
  const [selected, setSelected] = useState('')
  const [error, setError] = useState(false)
  const [denied, setDenied] = useState(false)
  // Changing the roster needs MANAGE_TEAMS for this team; reading it only VIEW_TEAMS and the directory. The
  // team's event list says which (canManage), so the change buttons are only offered to those who can use them.
  const [canManage, setCanManage] = useState(false)
  const [refused, setRefused] = useState(false)
  const [busy, setBusy] = useState(false)
  const [showing, setShowing] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)
  const candidateRequest = useRef<AbortController | null>(null)
  const rosterRequest = useRef<AbortController | null>(null)

  const load = useCallback(async (next?: string) => {
    rosterRequest.current?.abort()
    const controller = new AbortController()
    rosterRequest.current = controller
    try {
      const page = await readRoster(teamId, next, controller.signal)
      if (controller.signal.aborted) return
      if (page === 'denied') { setDenied(true); return }
      setMembers(previous => next ? [...(previous ?? []), ...page.items] : page.items)
      setCursor(page.nextCursor)
      setError(false)
    } catch {
      if (!controller.signal.aborted) {
        setError(true)
        setMembers(previous => previous ?? [])
      }
    } finally {
      if (rosterRequest.current === controller) rosterRequest.current = null
    }
  }, [teamId])

  useEffect(() => {
    void load()
    return () => rosterRequest.current?.abort()
  }, [load, revision])
  useEffect(() => () => candidateRequest.current?.abort(), [])
  useEffect(() => {
    let live = true
    readTeamEvents(teamId).then(result => { if (live) setCanManage(result !== 'denied' && result.canManage) },
      () => { if (live) setCanManage(false) })
    return () => { live = false }
  }, [teamId])

  async function findMember(event: FormEvent) {
    event.preventDefault()
    candidateRequest.current?.abort()
    const controller = new AbortController()
    candidateRequest.current = controller
    setError(false)
    setCandidates([])
    setSelected('')
    try {
      const page = await fetchMemberPage(search, undefined, controller.signal)
      if (controller.signal.aborted) return
      if (page === 'denied') { setDenied(true); return }
      setCandidates(page.items)
      setSelected(page.items[0]?.id ?? '')
    } catch {
      if (!controller.signal.aborted) setError(true)
    } finally {
      if (candidateRequest.current === controller) candidateRequest.current = null
    }
  }

  async function change(memberId: string, method: 'POST' | 'DELETE') {
    setBusy(true)
    setError(false)
    setRefused(false)
    try {
      // A refused change is not a refused roster: keep the list and say who may change it.
      if (await changeAssignment(teamId, memberId, method, csrfToken) === 'denied') { setRefused(true); return }
      setMembers(null)
      setRevision(value => value + 1)
      onChanged()
    } catch {
      setError(true)
    } finally {
      setBusy(false)
    }
  }

  // Without a member-directory grant, no member names or IDs are shown.
  if (denied) return <p className="muted">{t.denied}</p>
  return (
    <section aria-label={t.roster} className="stack">
      {refused && <p role="alert">{t.notAllowed}</p>}
      {error && <><p role="alert">{t.error}</p><button type="button" onClick={() => {
        setError(false); setMembers(null); void load()
      }}>{t.retry}</button></>}
      {members === null ? <p role="status">{t.loading}</p>
        : members.length === 0 ? <p>{t.empty}</p>
          // Tapping a name opens the contacts; removing from the team sits inside, as a quiet link.
          : <ul className="rows card member-rows">{members.map(member => <li key={member.id} className={showing === member.id ? 'pad wide' : 'pad'}>
            <button type="button" className="row-toggle" aria-expanded={showing === member.id}
              onClick={() => setShowing(showing === member.id ? null : member.id)}>{member.firstName} {member.lastName}</button>
            {showing === member.id && <div className="stack">
              <MemberDetailsView memberId={member.id} language={language} onClose={() => setShowing(null)} />
              {canManage && <button type="button" className="danger-quiet" disabled={busy} onClick={() => { void change(member.id, 'DELETE') }}>
                {t.remove}
              </button>}
            </div>}
          </li>)}</ul>}
      {cursor && <button type="button" disabled={busy} onClick={() => { void load(cursor) }}>{t.more}</button>}
      {canManage && <>
      <h2>{t.addTitle}</h2>
      <form className="search" onSubmit={event => { void findMember(event) }}>
        <label htmlFor="team-member-search">{t.search}</label>
        <input id="team-member-search" value={search} maxLength={100} onChange={event => setSearch(event.target.value)} />
        <button type="submit">{t.find}</button>
      </form>
      <Reveal label={t.takeOver} quiet>
        <TakeOver teamId={teamId} t={t} csrfToken={csrfToken} onChanged={() => { setMembers(null); setRevision(value => value + 1); onChanged() }} />
      </Reveal>
      {candidates.length > 0 && <form className="search" onSubmit={event => {
        event.preventDefault()
        if (selected) void change(selected, 'POST')
      }}>
        <select aria-label={t.search} value={selected} onChange={event => setSelected(event.target.value)}>
          {candidates.map(member => <option key={member.id} value={member.id}>
            {member.firstName} {member.lastName}
          </option>)}
        </select>
        <button type="submit" disabled={!selected || busy}>{t.add}</button>
      </form>}
      </>}
    </section>
  )
}

/**
 * The season move (OpenAPI 1.46.0, decision 95): pick another team, untick whoever stays, then move or add them all at
 * once. Moving needs MANAGE_TEAMS on both teams; the server decides.
 */
function TakeOver({ teamId, t, csrfToken, onChanged }: {
  teamId: string; t: (typeof words)[Language]; csrfToken: string; onChanged: () => void
}) {
  const [teams, setTeams] = useState<Team[] | null>(null)
  const [source, setSource] = useState('')
  const [people, setPeople] = useState<{ id: string; firstName: string; lastName: string }[] | null>(null)
  const [picked, setPicked] = useState<Set<string>>(new Set())
  const [mode, setMode] = useState<'move' | 'add'>('move')
  const [busy, setBusy] = useState(false)
  const [outcome, setOutcome] = useState<BulkAssignment | 'denied' | 'error' | null>(null)

  useEffect(() => {
    let active = true
    readTeams().then(list => { if (active) setTeams(list === 'denied' ? [] : list.filter(team => team.id !== teamId)) },
      () => { if (active) setTeams([]) })
    return () => { active = false }
  }, [teamId])
  useEffect(() => {
    if (!source) return
    const controller = new AbortController()
    setPeople(null)
    readWholeRoster(source, controller.signal).then(list => {
      if (controller.signal.aborted) return
      const all = list === 'denied' ? [] : list
      setPeople(all)
      setPicked(new Set(all.map(person => person.id)))
    }, () => { if (!controller.signal.aborted) setOutcome('error') })
    return () => controller.abort()
  }, [source])

  async function run() {
    setBusy(true); setOutcome(null)
    try {
      const result = await assignInBulk(teamId, [...picked].slice(0, 200), mode === 'move' ? source : null, csrfToken)
      setOutcome(result)
      if (result !== 'denied') { onChanged(); setSource(''); setPeople(null) }
    } catch { setOutcome('error') } finally { setBusy(false) }
  }

  if (teams === null) return <p role="status">…</p>
  if (teams.length === 0) return <p className="muted">{t.noOther}</p>
  return <div className="card pad stack">
    <h2>{t.takeOver}</h2>
    <label>{t.fromTeam}<select value={source} onChange={event => { setSource(event.target.value); setOutcome(null) }}>
      <option value="">{t.choose}</option>
      {teams.map(team => <option key={team.id} value={team.id}>{team.name}</option>)}
    </select></label>
    {source && people === null && <p role="status">…</p>}
    {people && people.length > 0 && <>
      <fieldset><legend>{t.roster}</legend>
        {people.map(person => <label key={person.id}><input type="checkbox" checked={picked.has(person.id)} disabled={busy}
          onChange={event => {
            const next = new Set(picked)
            if (event.target.checked) next.add(person.id); else next.delete(person.id)
            setPicked(next)
          }} /> {person.firstName} {person.lastName}</label>)}
      </fieldset>
      <fieldset><legend>{t.takeOver}</legend>
        <label><input type="radio" name="take-over-mode" checked={mode === 'move'} onChange={() => setMode('move')} /> {t.move}</label>
        <label><input type="radio" name="take-over-mode" checked={mode === 'add'} onChange={() => setMode('add')} /> {t.addBoth}</label>
      </fieldset>
      <button type="button" className="btn primary" disabled={busy || picked.size === 0} onClick={() => { void run() }}>
        {t.takeOverButton.replace('{n}', String(Math.min(picked.size, 200)))}</button>
    </>}
    {people && people.length === 0 && <p>{t.empty}</p>}
    {outcome === 'denied' && <p role="alert">{t.moveDenied}</p>}
    {outcome === 'error' && <p role="alert">{t.error}</p>}
    {typeof outcome === 'object' && outcome && <p role="status">{t.tookOver.replace('{added}', String(outcome.added))
      .replace('{already}', String(outcome.alreadyIn)).replace('{removed}', String(outcome.removed))}</p>}
  </div>
}

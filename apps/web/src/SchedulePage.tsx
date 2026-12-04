import { useState } from 'react'
import type { Language } from './language'
import { AnswerButtons, DateBlock, NoticeLine, eventWords, fill, shortWhen } from './EventBits'
import { answerable, answerOpenEvents, formatWhen } from './events'
import { byDay, forPerson, openTrainings, people } from './schedule'
import { routeHash } from './routes'
import { useMyEvents } from './useMyEvents'

const words = {
  de: { open: '{name} · {team}: {count} Trainings ohne Antwort', allYes: 'Bei allen Ja', allYesDone: '{count} Trainings mit Ja beantwortet.', allYesHint: 'Bereits beantwortete Trainings und Abwesenheiten bleiben, wie sie sind.', venues: 'Belegung der Plätze und Hallen', called: 'Aufgeboten', title: 'Termine', who: 'Für wen', everyone: 'Alle', empty: 'Keine Termine in den nächsten acht Wochen.', emptyFor: 'Für {name} keine Termine in den nächsten acht Wochen.', more: 'Weitere Termine folgen später.' },
  en: { open: '{name} · {team}: {count} trainings without an answer', allYes: 'Yes to all', allYesDone: 'Answered Yes to {count} trainings.', allYesHint: 'Trainings already answered and absences stay as they are.', venues: 'When fields and halls are booked', called: 'Called up', title: 'Schedule', who: 'For whom', everyone: 'Everyone', empty: 'No events in the next eight weeks.', emptyFor: 'No events for {name} in the next eight weeks.', more: 'More events follow later.' },
  fr: { open: '{name} · {team} : {count} entraînements sans réponse', allYes: 'Oui à tous', allYesDone: 'Oui répondu à {count} entraînements.', allYesHint: 'Les entraînements déjà répondus et les absences restent inchangés.', venues: 'Occupation des terrains et salles', called: 'Convoqué', title: 'Agenda', who: 'Pour qui', everyone: 'Tous', empty: 'Aucun événement dans les huit prochaines semaines.', emptyFor: 'Aucun événement pour {name} dans les huit prochaines semaines.', more: 'D’autres événements suivent plus tard.' },
  it: { open: '{name} · {team}: {count} allenamenti senza risposta', allYes: 'Sì a tutti', allYesDone: 'Risposto sì a {count} allenamenti.', allYesHint: 'Gli allenamenti già risposti e le assenze restano invariati.', venues: 'Occupazione di campi e palestre', called: 'Convocato', title: 'Calendario', who: 'Per chi', everyone: 'Tutti', empty: 'Nessun evento nelle prossime otto settimane.', emptyFor: 'Nessun evento per {name} nelle prossime otto settimane.', more: 'Altri eventi seguiranno.' },
} satisfies Record<Language, Record<string, string>>

/** The next eight weeks by day, filtered by family member, with answers in place. */
export function SchedulePage({ language, csrfToken, self }: { language: Language; csrfToken: string; self: string | null }) {
  const t = { ...eventWords[language], ...words[language] }
  const { events, truncated, state, busy, notice, respond, reload } = useMyEvents(csrfToken)
  const [personId, setPersonId] = useState<string | null>(null)
  const [filling, setFilling] = useState(false)
  const [filled, setFilled] = useState<{ ok: boolean; text: string } | null>(null)
  const everyone = events ? people(events, self) : []
  const shown = events ? forPerson(events, personId) : []
  const chosen = everyone.find(person => person.id === personId)
  const open = events ? openTrainings(forPerson(events, personId)) : []
  async function yesToAll(memberId: string, eventIds: string[]) {
    setFilling(true); setFilled(null)
    try {
      const outcome = await answerOpenEvents(memberId, eventIds, 'YES', csrfToken)
      setFilled(typeof outcome === 'object' ? { ok: true, text: fill(t.allYesDone, { count: String(outcome.answered) }) }
        : { ok: false, text: outcome === 'denied' ? t.denied : t.failed })
    } catch { setFilled({ ok: false, text: t.failed }) } finally { setFilling(false); reload() }
  }
  return <>
    <h1>{t.title}</h1>
    {state === 'loading' && <p role="status">{t.loading}</p>}
    {state === 'error' && <p role="alert">{t.error}</p>}
    {state === 'ready' && everyone.length > 1 && <div role="group" aria-label={t.who} className="chips">
      <button type="button" className={personId === null ? 'btn chip on' : 'btn chip'} aria-pressed={personId === null}
        onClick={() => setPersonId(null)}>{t.everyone}</button>
      {everyone.map(person => <button key={person.id} type="button" className={personId === person.id ? 'btn chip on' : 'btn chip'}
        aria-pressed={personId === person.id} onClick={() => setPersonId(person.id)}>{person.id === self ? t.you : person.firstName}</button>)}
    </div>}
    {/* "Yes to all" (1.44.0): open trainings without an answer, per person and team. */}
    {open.length > 0 && <section className="card pad stack" aria-label={t.allYes}>
      {open.map(group => {
        const text = fill(t.open, { name: group.person.id === self ? t.you : group.person.firstName, team: group.teamName, count: String(group.eventIds.length) })
        // Several "Yes to all" buttons must be told apart in a screen reader's list of buttons.
        return <div key={group.person.id + group.teamName} className="todo">
          <span>{text}</span>
          <button type="button" className="btn" aria-label={`${t.allYes}: ${text}`} disabled={filling || busy}
            onClick={() => { void yesToAll(group.person.id, group.eventIds) }}>{t.allYes}</button>
        </div>
      })}
      <p className="muted small">{t.allYesHint}</p>
    </section>}
    {filled && <p role={filled.ok ? 'status' : 'alert'}>{filled.text}</p>}
    {state === 'ready' && shown.length === 0 && <p className="muted">{chosen ? fill(t.emptyFor, { name: chosen.firstName }) : t.empty}</p>}
    {/* One list: each card's date block already names the day, so there are no day headings. */}
    {shown.length > 0 && <div className="stack">
      {byDay(shown).flatMap(group => group.events).map(event => {
        return <article key={event.id} className="card event-card" aria-label={event.title}>
          <a className="event-link" href={routeHash({ page: 'event', eventId: event.id })}>
            <DateBlock instant={event.startsAt} language={language} />
            <span className="event-text">
              <span className="tags"><span className="muted small">{event.title !== t[event.kind] ? t[event.kind] + ' · ' : ''}{event.teamName}</span>
                {event.cancelled && <span className="open">{t.cancelled}</span>}
                {!event.cancelled && event.for.some(person => person.squad?.called) && <span className="chip-tag">{t.called}</span>}</span>
              <b>{event.title}</b>
              <span className="muted">{formatWhen(event, language, false)}{event.location ? ' · ' + event.location : ''}</span>
              {event.answersUntil && answerable(event) && <span className="muted small">{fill(t.until, { when: shortWhen(event.answersUntil, language) })}</span>}
            </span>
          </a>
          {!event.cancelled && event.for.map(person => <AnswerButtons key={person.id} event={event} person={person} self={self}
            language={language} busy={busy} compact onAnswer={(e, id, current, next) => { void respond(e, id, current, next) }} />)}
        </article>
      })}
    </div>}
    {truncated && <p className="muted">{t.more}</p>}
    <p><a href={routeHash({ page: 'venues' })}>{t.venues}</a></p>
    <NoticeLine notice={notice} language={language} />
  </>
}

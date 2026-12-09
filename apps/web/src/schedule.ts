import { answerable, type MyEvent } from './events'
import type { Ride, RideList } from './rides'

export type Person = { id: string; firstName: string }

/** Every answer still missing for the member or their children, soonest first; only events that can still be answered. */
export function missingAnswers(events: MyEvent[], now = Date.now()): { event: MyEvent; person: Person }[] {
  return events.filter(event => answerable(event, now)).flatMap(event => event.for
    .filter(person => person.response === null)
    .map(person => ({ event, person: { id: person.id, firstName: person.firstName } })))
}

/**
 * "Yes to all" (OpenAPI 1.44.0): per person and team, the open trainings still without an answer, soonest first, at
 * most 60 (the API's limit). Only groups of two or more: for one training the answer buttons are as quick.
 */
export function openTrainings(events: MyEvent[], now = Date.now()): { person: Person; teamName: string; eventIds: string[] }[] {
  const groups = new Map<string, { person: Person; teamName: string; eventIds: string[] }>()
  for (const event of [...events].sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt))) {
    if (event.kind !== 'TRAINING' || event.cancelled || !answerable(event, now)) continue
    for (const person of event.for) {
      if (person.response !== null) continue
      const key = `${person.id} ${event.teamId}`
      const group = groups.get(key) ?? { person: { id: person.id, firstName: person.firstName }, teamName: event.teamName, eventIds: [] }
      if (group.eventIds.length < 60) group.eventIds.push(event.id)
      groups.set(key, group)
    }
  }
  return [...groups.values()].filter(group => group.eventIds.length > 1)
}

/** The people the schedule concerns, the member first, then children by first name. */
export function people(events: MyEvent[], self: string | null): Person[] {
  const seen = new Map<string, Person>()
  for (const event of events) for (const person of event.for) if (!seen.has(person.id)) seen.set(person.id, { id: person.id, firstName: person.firstName })
  return [...seen.values()].sort((a, b) => a.id === self ? -1 : b.id === self ? 1 : a.firstName.localeCompare(b.firstName))
}

/** Events concerning one person (null: everyone), with only that person's answer rows. */
export function forPerson(events: MyEvent[], personId: string | null): MyEvent[] {
  if (personId === null) return events
  return events.filter(event => event.for.some(person => person.id === personId))
    .map(event => ({ ...event, for: event.for.filter(person => person.id === personId) }))
}

/** The local calendar day of an instant as YYYY-MM-DD. */
export function dayKey(instant: string): string {
  const date = new Date(instant)
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
}

/** The Monday (local, YYYY-MM-DD) of the week an instant falls in; weeks start on Monday as in Switzerland. */
export function mondayOf(instant: string): string {
  const date = new Date(instant)
  date.setDate(date.getDate() - ((date.getDay() + 6) % 7))
  return dayKey(date.toISOString())
}

/** Events grouped by the week they start in, in order; each group is keyed by its Monday. */
export function byWeek(events: MyEvent[]): { monday: string; events: MyEvent[] }[] {
  const groups: { monday: string; events: MyEvent[] }[] = []
  for (const event of [...events].sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt))) {
    const monday = mondayOf(event.startsAt)
    const last = groups[groups.length - 1]
    if (last?.monday === monday) last.events.push(event)
    else groups.push({ monday, events: [event] })
  }
  return groups
}

/** Events starting within the next seven days. */
export function nextSevenDays(events: MyEvent[], now = Date.now()): MyEvent[] {
  const end = now + 7 * 24 * 3600 * 1000
  return events.filter(event => Date.parse(event.endsAt) > now && Date.parse(event.startsAt) < end)
}

/**
 * A ride worth offering on Start: the member or a child answered Yes and has no seat yet, nobody of the family drives
 * to the event, and a ride there (or both ways) still has a free seat before it leaves. The earliest one wins.
 */
export function rideSuggestion(event: MyEvent, rides: RideList, now = Date.now()): { person: Person; ride: Ride; free: number } | null {
  if (event.cancelled || rides.items.some(ride => ride.mine)) return null
  const booked = new Set(rides.items.flatMap(ride => ride.booked))
  const mayBook = new Set(rides.people.map(person => person.id))
  const going = event.for.find(person => person.response === 'YES' && mayBook.has(person.id) && !booked.has(person.id))
  if (!going) return null
  const ride = rides.items
    .filter(item => item.direction !== 'BACK' && item.seats > item.passengers.length && Date.parse(item.departsAt) > now)
    .sort((a, b) => Date.parse(a.departsAt) - Date.parse(b.departsAt))[0]
  return ride ? { person: { id: going.id, firstName: going.firstName }, ride, free: ride.seats - ride.passengers.length } : null
}

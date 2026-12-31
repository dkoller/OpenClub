import { describe, expect, it } from 'vitest'
import type { MyEvent } from './events'
import type { Ride, RideList } from './rides'
import { byWeek, dayKey, mondayOf, forPerson, missingAnswers, nextSevenDays, people, rideSuggestion, openTrainings } from './schedule'

const now = Date.parse('2026-11-23T08:00:00Z')
const event = (id: string, startsAt: string, forList: MyEvent['for'], cancelled = false): MyEvent => ({
  id, teamId: 't', teamName: 'U12', kind: 'TRAINING', title: id, startsAt,
  endsAt: new Date(Date.parse(startsAt) + 3600000).toISOString(), location: null, notes: null, cancelled,
  counts: { yes: 0, no: 0, maybe: 0 }, for: forList, venueId: null, venueName: null, answersUntil: null,
})
const me = { id: 'm', firstName: 'Andrea', response: null, note: null, squad: null }
const lea = { id: 'l', firstName: 'Lea', response: null, note: null, squad: null }
const noah = { id: 'n', firstName: 'Noah', response: 'YES' as const, note: null, squad: null }

describe('schedule helpers', () => {
  const events = [
    event('past', '2026-11-22T10:00:00Z', [lea]),
    event('cancelled', '2026-11-24T10:00:00Z', [lea], true),
    event('match', '2026-11-28T09:00:00Z', [lea, noah]),
    event('later', '2026-12-10T09:00:00Z', [me]),
  ]

  it('lists only answers that are missing and still possible', () => {
    expect(missingAnswers(events, now).map(item => `${item.event.id}:${item.person.firstName}`)).toEqual(['match:Lea', 'later:Andrea'])
  })

  it('puts the member first, then children by name', () => {
    expect(people(events, 'm').map(person => person.firstName)).toEqual(['Andrea', 'Lea', 'Noah'])
    expect(people(events, null).map(person => person.firstName)).toEqual(['Andrea', 'Lea', 'Noah'])
    // The member comes first even when their name sorts after the children's.
    const zoe = { ...me, firstName: 'Zoe' }
    expect(people([event('x', '2026-11-28T09:00:00Z', [lea, zoe, noah])], 'm').map(person => person.firstName)).toEqual(['Zoe', 'Lea', 'Noah'])
  })

  it('filters events and answer rows to one person', () => {
    expect(forPerson(events, null)).toBe(events)
    const noahs = forPerson(events, 'n')
    expect(noahs.map(item => item.id)).toEqual(['match'])
    expect(noahs[0]!.for).toEqual([noah])
  })

  it('groups by the week an event starts in (Monday first) and keeps the next week', () => {
    expect(byWeek(events).map(group => [group.monday, group.events.length])).toEqual([['2026-11-16', 1], ['2026-11-23', 2], ['2026-12-07', 1]])
    expect(byWeek([events[2]!, events[2]!])).toHaveLength(1)
    expect(mondayOf('2026-11-29T12:00:00Z')).toBe('2026-11-23')
    expect(mondayOf('2026-11-30T12:00:00Z')).toBe('2026-11-30')
    expect(dayKey('2026-11-28T09:00:00Z')).toMatch(/^2026-11-28$/)
    expect(nextSevenDays(events, now).map(item => item.id)).toEqual(['cancelled', 'match'])
  })
})

describe('ride suggestion', () => {
  const match = event('match', '2026-11-28T09:00:00Z', [{ id: 'l', firstName: 'Lea', response: 'YES', note: null, squad: null }, { id: 'n', firstName: 'Noah', response: 'NO', note: null, squad: null }])
  const ride = (id: string, change: Partial<Ride> = {}): Ride => ({ id, driver: 'Sara K.', mine: false, direction: 'THERE', seats: 3,
    meetingPoint: 'Bahnhof', departsAt: '2026-11-28T08:20:00Z', driverPhone: null, passengers: [], booked: [], ...change })
  const list = (items: Ride[], people = [{ id: 'l', firstName: 'Lea' }, { id: 'n', firstName: 'Noah' }]): RideList => ({ items, people, canOffer: true, requests: [] })
  const taken = { displayName: 'Tim A.', phone: null }

  it('offers the earliest ride there with a free seat to the child who is coming', () => {
    const result = rideSuggestion(match, list([ride('late', { departsAt: '2026-11-28T08:40:00Z' }), ride('early', { passengers: [taken, taken] })]), now)
    expect(result?.ride.id).toBe('early')
    expect(result?.person.firstName).toBe('Lea')
    expect(result?.free).toBe(1)
    expect(rideSuggestion(match, list([ride('both', { direction: 'BOTH' })]), now)?.ride.id).toBe('both')
  })

  it('stays quiet when nobody is coming, the seat is booked, the family drives, or no ride fits', () => {
    expect(rideSuggestion(event('m', '2026-11-28T09:00:00Z', [{ id: 'l', firstName: 'Lea', response: null, note: null, squad: null }]), list([ride('a')]), now)).toBeNull()
    expect(rideSuggestion(match, list([ride('a', { booked: ['l'] }), ride('b')]), now)).toBeNull()
    expect(rideSuggestion(match, list([ride('a', { mine: true }), ride('b')]), now)).toBeNull()
    expect(rideSuggestion(match, list([ride('full', { seats: 1, passengers: [taken] }), ride('back', { direction: 'BACK' })]), now)).toBeNull()
    expect(rideSuggestion(match, list([ride('gone', { departsAt: '2026-11-20T08:00:00Z' })]), now)).toBeNull()
    expect(rideSuggestion(match, list([ride('a')], []), now)).toBeNull()
    expect(rideSuggestion({ ...match, cancelled: true }, list([ride('a')]), now)).toBeNull()
  })
})

describe('openTrainings', () => {
  const training = (id: string, startsAt: string, forList: MyEvent['for'], extra: Partial<MyEvent> = {}): MyEvent =>
    ({ ...event(id, startsAt, forList), kind: 'TRAINING', ...extra })
  it('groups open trainings without an answer by person and team, two or more only', () => {
    const events: MyEvent[] = [
      training('t2', '2026-11-26T17:00:00Z', [lea, me]),
      training('t1', '2026-11-24T17:00:00Z', [lea, me]),
      training('t3', '2026-11-27T17:00:00Z', [lea, { ...me, response: 'NO' }]),
      training('other', '2026-11-25T17:00:00Z', [lea], { teamId: 'team-2', teamName: 'Seniors' }),
      training('gone', '2026-11-28T17:00:00Z', [lea], { cancelled: true }),
      training('late', '2026-11-29T17:00:00Z', [lea], { answersUntil: '2026-11-22T00:00:00Z' }),
      training('past', '2026-11-22T17:00:00Z', [lea]),
      { ...event('match', '2026-11-30T17:00:00Z', [lea]), kind: 'MATCH' as const },
    ]
    expect(openTrainings(events, now)).toEqual([
      { person: { id: 'l', firstName: 'Lea' }, teamName: events[0].teamName, eventIds: ['t1', 't2', 't3'] },
      { person: { id: 'm', firstName: 'Andrea' }, teamName: events[0].teamName, eventIds: ['t1', 't2'] },
    ])
  })
  it('lists at most 60 per group', () => {
    const many = Array.from({ length: 70 }, (_, i) => training(`t${i}`, new Date(now + (i + 1) * 86_400_000).toISOString(), [lea]))
    expect(openTrainings(many, now)[0].eventIds).toHaveLength(60)
  })
})

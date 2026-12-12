import { useEffect, useMemo, useState } from 'react'
import * as api from '../api'
import type { LavaEvent } from '../types'
import { EventCard, SampleTag } from './shared'

export default function Events() {
  const [events, setEvents] = useState<api.Result<LavaEvent[]> | null>(null)
  const [city, setCity] = useState('All')

  useEffect(() => {
    api.events().then(setEvents)
  }, [])

  const cities = useMemo(() => ['All', ...new Set(events?.data.map((e) => e.city) ?? [])], [events])
  const shown = events?.data.filter((e) => city === 'All' || e.city === city) ?? []

  return (
    <section className="card">
      <div className="head">
        <h2>Events <SampleTag show={!!events && !events.live} /></h2>
        <div className="seg" role="group" aria-label="Filter by city">
          {cities.map((c) => (
            <button key={c} className={c === city ? '' : 'ghost'} aria-pressed={c === city} onClick={() => setCity(c)}>{c}</button>
          ))}
        </div>
      </div>
      {!events ? <p className="muted">Loading…</p> : shown.length === 0 ? <p className="muted">No events here yet.</p> : shown.map((e) => <EventCard key={e.id} e={e} />)}
    </section>
  )
}

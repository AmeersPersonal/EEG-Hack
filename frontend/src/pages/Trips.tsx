import { useEffect, useState } from 'react'
import * as api from '../api'
import { useStore } from '../store'
import type { LavaEvent } from '../types'

// Flights come live from Bilt (sign-in needed). We only search: booking happens on Bilt via the link.

const CABINS = ['economy', 'premium_economy', 'business', 'first']
const when = (iso: string) => new Date(iso).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' })

export default function Trips() {
  const { online, signedIn } = useStore()
  const [events, setEvents] = useState<LavaEvent[]>([])
  const [eventId, setEventId] = useState(() => sessionStorage.getItem('bilt-concierge-trip-event') ?? '')
  const [home, setHome] = useState('NYC')
  const [from, setFrom] = useState('JFK')
  const [to, setTo] = useState('BOS')
  const [depart, setDepart] = useState('')
  const [back, setBack] = useState('')
  const [cabin, setCabin] = useState('economy')
  const [trip, setTrip] = useState<api.Trip | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => { api.events().then((r) => setEvents(r.data)) }, [])

  async function run(call: () => Promise<api.Trip>) {
    setBusy(true)
    setError(null)
    try {
      setTrip(await call())
    } catch (e) {
      setTrip(null)
      setError(e instanceof Error ? e.message : String(e))
    }
    setBusy(false)
  }

  if (!online) return <section className="card empty"><h2>Trips</h2><p className="muted">Backend offline.</p></section>

  return (
    <div className="stack">
      <section className="card">
        <h2>Trips</h2>
        {!signedIn && <p className="notice">Flights are live from Bilt. Sign in on the Account page first.</p>}
        <h3>Fly to an event</h3>
        <div className="row">
          <label className="field grow"><span className="label">Event</span>
            <select value={eventId} onChange={(e) => setEventId(e.target.value)}>
              <option value="">Choose…</option>
              {events.map((e) => <option key={e.id} value={e.id}>{e.name} · {e.city} · {e.date}</option>)}
            </select></label>
          <label className="field"><span className="label">From</span><input value={home} onChange={(e) => setHome(e.target.value.toUpperCase())} maxLength={30} /></label>
          <button disabled={busy || !eventId} onClick={() => run(() => api.planTrip(eventId, home.trim() || undefined))}>{busy ? 'Searching…' : 'Plan trip'}</button>
        </div>
        <h3>Or search flights</h3>
        <div className="row">
          <label className="field"><span className="label">From</span><input value={from} onChange={(e) => setFrom(e.target.value.toUpperCase())} maxLength={30} /></label>
          <label className="field"><span className="label">To</span><input value={to} onChange={(e) => setTo(e.target.value.toUpperCase())} maxLength={30} /></label>
          <label className="field"><span className="label">Depart</span><input type="date" value={depart} onChange={(e) => setDepart(e.target.value)} /></label>
          <label className="field"><span className="label">Return</span><input type="date" value={back} min={depart} onChange={(e) => setBack(e.target.value)} /></label>
          <label className="field"><span className="label">Cabin</span>
            <select value={cabin} onChange={(e) => setCabin(e.target.value)}>{CABINS.map((c) => <option key={c} value={c}>{c.replace('_', ' ')}</option>)}</select></label>
          <button disabled={busy || !from || !to || !depart} onClick={() => run(() => api.searchFlights({ origin: from, destination: to, departureDate: depart, returnDate: back || undefined, cabinClass: cabin }))}>Search</button>
        </div>
        {error && <p className="error small">{error}</p>}
      </section>

      {trip && (
        <div className="two">
          <section className="card two-span">
            <h2>Flights <small className="tag">Bilt, live</small></h2>
            {trip.flights.flights.length === 0 ? <p className="muted">No flights found.</p> : (
              <ul className="list">
                {trip.flights.flights.map((f) => (
                  <li key={f.offerId + f.cabin}>
                    <div className="grow">
                      <strong>{f.airline} · {f.cabin}</strong>
                      {f.legs.map((l, i) => <span key={i} className="muted">{l.origin} → {l.destination} · {when(l.departingAt)} to {when(l.arrivingAt)} · {l.stops === 0 ? 'nonstop' : `${l.stops} stop${l.stops > 1 ? 's' : ''}`}</span>)}
                    </div>
                    <div className="buy">
                      <span className="price">{f.cashPrice}</span>
                      <span className="muted small">or {f.pointsRequired.toLocaleString()} pts</span>
                      {f.bookingLink && <a className="button ghost" href={f.bookingLink} target="_blank" rel="noopener noreferrer">Book on Bilt ↗</a>}
                    </div>
                  </li>
                ))}
              </ul>
            )}
            {trip.flights.truncated && trip.flights.moreOptionsLink && <p className="small"><a href={trip.flights.moreOptionsLink.replace(/^.*\((https?:[^)]+)\).*$/, '$1')} target="_blank" rel="noopener noreferrer">More options on Bilt ↗</a></p>}
            <p className="muted small">The concierge only searches. Booking and payment happen on Bilt.</p>
          </section>
          {trip.events.length > 0 && (
            <section className="card two-span">
              <h2>On while you're there</h2>
              <ul className="list compact">{trip.events.map((e) => <li key={e.id}><span>{e.name} · {e.date}</span><span className="muted">{e.perk}</span></li>)}</ul>
            </section>
          )}
        </div>
      )}
    </div>
  )
}

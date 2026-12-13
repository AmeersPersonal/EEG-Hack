import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import type { LavaEvent, Suggestion } from '../types'

// Everything the concierge can look up without a question: public game schedules, LAVA events with
// their perks, and product picks. Each tab loads only when opened.

type Tab = 'games' | 'events' | 'picks'

export default function Explore() {
  const { online } = useStore()
  const [tab, setTab] = useState<Tab>('games')
  if (online === null) return <section className="card empty"><p className="muted">Checking…</p></section>
  if (!online) return <section className="card empty"><h2>Explore</h2><p className="muted">Backend offline. It will reconnect on its own.</p></section>
  return (
    <div className="stack">
      <div className="explore-bar">
        <div className="chips" role="group" aria-label="What to browse">
          {([['games', 'Games'], ['events', 'Events and perks'], ['picks', 'Picks for you']] as const).map(([id, label]) => (
            <button key={id} type="button" aria-pressed={tab === id} className={`chip ${tab === id ? 'on' : ''}`} onClick={() => setTab(id)}>{tab === id ? '✓ ' : ''}{label}</button>
          ))}
        </div>
        <div className="chips">
          <Link className="tablink" to="/trips">Trips →</Link>
          <Link className="tablink" to="/gameday">Game day →</Link>
        </div>
      </div>
      {tab === 'games' && <Games />}
      {tab === 'events' && <Events />}
      {tab === 'picks' && <Picks />}
    </div>
  )
}

/** The sports cache has no fixed public shape yet, so read the common field names and ignore the rest. */
function label(g: api.Game): string {
  const s = (k: string) => (typeof g[k] === 'string' ? (g[k] as string) : undefined)
  const home = s('homeTeam') ?? s('home') ?? s('home_team') ?? s('homeName')
  const away = s('awayTeam') ?? s('away') ?? s('away_team') ?? s('awayName')
  return home && away ? `${away} at ${home}` : s('name') ?? s('title') ?? s('id') ?? 'Game'
}
function startOf(g: api.Game): string {
  const v = (g.startUtc ?? g.startTime ?? g.start ?? g.start_time ?? g.startsAt ?? g.date) as string | undefined
  if (!v) return 'TBD'
  // A bare YYYY-MM-DD has no time: show the calendar date as is (new Date() would read it as UTC midnight).
  const day = /^(\d{4})-(\d{2})-(\d{2})$/.exec(v)
  if (day) return new Date(Number(day[1]), Number(day[2]) - 1, Number(day[3])).toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' })
  const d = new Date(v)
  return isNaN(d.getTime()) ? v : d.toLocaleString(undefined, { weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' })
}

function Games() {
  const { fanId } = useStore()
  const [mine, setMine] = useState(true)
  const [league, setLeague] = useState('NBA')
  const [team, setTeam] = useState('')
  const [games, setGames] = useState<api.Game[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  const [attempt, setAttempt] = useState(0)

  // Typing a team name waits for a pause, and an older answer never overwrites a newer one.
  useEffect(() => {
    let stale = false
    setGames(null)
    setError(null)
    const timer = window.setTimeout(() => {
      const load = mine && fanId
        ? api.fanGames(fanId).then((r) => r.games ?? [])
        : api.sportsGames({ league, team: team.trim() })
      load.then((g) => { if (!stale) setGames(g) }, (e) => { if (!stale) setError(e instanceof Error ? e.message : String(e)) })
    }, mine ? 0 : 300)
    return () => { stale = true; window.clearTimeout(timer) }
  }, [mine, fanId, league, team, attempt])

  return (
    <section className="card">
      <h2>Games</h2>
      <div className="row">
        {fanId && <div className="chips">
          <button type="button" className={`chip ${mine ? 'on' : ''}`} aria-pressed={mine} onClick={() => setMine(true)}>My team</button>
          <button type="button" className={`chip ${!mine ? 'on' : ''}`} aria-pressed={!mine} onClick={() => setMine(false)}>Everyone</button>
        </div>}
        {!mine && <>
          <label className="field"><span className="label">League</span>
            <select value={league} onChange={(e) => setLeague(e.target.value)}><option value="">All leagues</option><option>NBA</option><option>MLB</option><option>NFL</option><option>NHL</option><option>MLS</option></select></label>
          <label className="field grow"><span className="label">Team</span>
            <input value={team} onChange={(e) => setTeam(e.target.value)} placeholder="Miami Heat" /></label>
        </>}
      </div>
      {error && (
        <div className="notice" role="alert">
          <p>Games aren't loading right now.</p>
          <button type="button" className="ghost small-btn" onClick={() => setAttempt((n) => n + 1)}>Try again</button>
        </div>
      )}
      {!games && !error && <p className="muted">Loading…</p>}
      {games && games.length === 0 && <p className="muted">No games in the next few weeks. The schedule cache may be empty or switched off.</p>}
      {games && games.length > 0 && (
        <ul className="list">
          {games.slice(0, 60).map((g, i) => (
            <li key={String(g.id ?? i)}>
              <div className="grow"><strong>{label(g)}</strong><span className="muted">{typeof g.league === 'string' ? `${g.league} · ` : ''}{startOf(g)}{g.venueName ? ` · ${String(g.venueName)}` : g.venue && typeof g.venue === 'string' ? ` · ${g.venue}` : ''}</span></div>
              <BuyTicket game={g} />
            </li>
          ))}
        </ul>
      )}
      <p className="muted small">Public schedules. A listing does not mean you are attending.</p>
    </section>
  )
}

/** A game's ticket, bought through Bilt checkout (cart); same cart id as Game Day, so it is never added twice. */
function BuyTicket({ game }: { game: api.Game }) {
  const { addItem, cart } = useStore()
  const price = (game.ticketPrice as { price_cents?: number } | undefined)?.price_cents
  if (typeof price !== 'number' || game.id == null || (game.status != null && game.status !== 'scheduled')) return null
  const id = `ticket-${String(game.id)}`
  if (cart.some((c) => c.id === id)) return <Link className="button small-btn" to="/cart">In cart</Link>
  return (
    <button type="button" className="small-btn" onClick={() => addItem({ id, name: `${label(game)} ticket`, partner: 'LAVA', priceCents: price })}>
      Buy with Bilt · {dollars(price)}
    </button>
  )
}

function Events() {
  const [events, setEvents] = useState<LavaEvent[] | null>(null)
  const [live, setLive] = useState(true)
  useEffect(() => { api.events().then((r) => { setEvents(r.data); setLive(r.live) }) }, [])
  return (
    <section className="card">
      <h2>Events and perks</h2>
      {!events ? <p className="muted">Loading…</p> : events.length === 0 ? <p className="muted">Nothing upcoming.</p> : (
        <ul className="list">
          {events.map((e) => (
            <li key={e.id}>
              <div className="grow"><strong>{e.name}</strong><span className="muted">{e.date} · {e.venue}, {e.city}{e.perk ? ` · ${e.perk}` : ''}</span></div>
                            <Link className="button ghost" to="/trips" onClick={() => sessionStorage.setItem('bilt-concierge-trip-event', e.id)}>Plan trip</Link>
            </li>
          ))}
        </ul>
      )}
      {!live && <p className="muted small">Backend not answering: showing saved events.</p>}
    </section>
  )
}

function Picks() {
  const [tags, setTags] = useState('')
  const [picks, setPicks] = useState<Suggestion[] | null>(null)
  const [live, setLive] = useState(true)
  const [busy, setBusy] = useState(false)
  async function load() {
    setBusy(true)
    const r = await api.suggestions({ preferences: tags.split(',').map((t) => t.trim()).filter(Boolean).slice(0, 20), bought: [] })
    setPicks(r.data)
    setLive(r.live)
    setBusy(false)
  }
  useEffect(() => { void load() }, [])
  return (
    <section className="card">
      <h2>Picks for you</h2>
      <div className="row">
        <label className="field grow"><span className="label">What are you into? (comma separated)</span>
          <input value={tags} onChange={(e) => setTags(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && load()} placeholder="basketball, dining, travel" /></label>
        <button onClick={load} disabled={busy}>{busy ? '…' : 'Update'}</button>
      </div>
      {picks && (
        <ul className="list">
          {picks.map((s) => (
            <li key={s.id}>
              <div className="grow"><strong>{s.name}</strong><span className="muted"><span className={`partner ${s.partner.toLowerCase()}`}>{s.partner}</span> {s.reason}</span></div>
                          </li>
          ))}
        </ul>
      )}
      {!live && <p className="muted small">Backend not answering: showing saved picks.</p>}
      <p className="muted small">Ask the concierge on the home page to turn a pick into an offer with a price.</p>
    </section>
  )
}

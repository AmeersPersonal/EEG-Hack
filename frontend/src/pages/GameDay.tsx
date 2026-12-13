import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import { teamColors } from '../teamColors'
import type { CatalogGame, EarnOption, GameDayPlan, NearbySpot, Partner, UpcomingGame } from '../types'

// "I'm going to the game": one read-only plan that mixes the SIMULATED LAVA fan context (perks, dining
// partner, earn options) with REAL Bilt restaurants and open tables. It never books. Dinner goes into
// the cart tagged so checkout can credit the points to the program the member picks.

const when = (iso: string, zone?: string) =>
  new Date(iso).toLocaleString(undefined, { weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit', ...(zone ? { timeZone: zone } : {}) })

export default function GameDay() {
  const { online, fanId, addItem, cart } = useStore()
  const [venue, setVenue] = useState('')
  const [party, setParty] = useState(2)
  const [spend, setSpend] = useState(40)
  const [plan, setPlan] = useState<GameDayPlan | null>(null)
  const [program, setProgram] = useState<Partner | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [games, setGames] = useState<UpcomingGame[]>([])
  const [here, setHere] = useState<string | null>(null)
  const [catalog, setCatalog] = useState<CatalogGame[]>([])
  const [fan, setFan] = useState<{ team?: string; tier?: string; seat?: string; pass?: string }>({})

  // Start from the fan's next home game, so the member rarely has to type a venue.
  useEffect(() => {
    if (!fanId) return
    api.fanProfile(fanId).then((p) => {
      const home = (p.document?.upcoming_games ?? []).filter((g) => g.home)
      setGames(home)
      const profile = p.document?.fan_profile
      setFan({ team: p.team, tier: profile?.tier, seat: profile?.seat_section ?? profile?.last_seat, pass: p.pass_id })
      setVenue((v) => v || home[0]?.venue || '')
    }, () => undefined)
  }, [fanId])

  // Every venue with an upcoming game in the catalog (SIMULATED demo games and any imported ones).
  useEffect(() => {
    api.sportsGames({}).then((g) => setCatalog(g as unknown as CatalogGame[]), () => setCatalog([]))
  }, [])

  const homeVenues = new Set(games.map((g) => g.venue.toLowerCase()))
  const seasonTickets = fan.tier === 'Season Ticket'
  const venues = venueList(catalog, homeVenues)

  function pick(name: string) {
    setVenue(name)
    void run(name)
  }

  async function run(chosen = venue) {
    if (!fanId || !chosen.trim()) return
    setBusy(true)
    setError(null)
    try {
      const p = await api.gameDayPlan(fanId, chosen.trim(), party)
      setPlan(p)
      setProgram(p.lava.earn_options?.[0]?.program ?? null)
    } catch (e) {
      setPlan(null)
      setError(e instanceof Error ? e.message : String(e))
    }
    setBusy(false)
  }

  async function checkIn() {
    if (!fanId) return
    setBusy(true)
    try {
      const r = await api.checkIn(fanId, venue.trim())
      const offers = r.qualifying_offers ?? []
      setHere(`Checked in (${r.total_checkins ?? '?'} total).${offers.length ? ` Unlocked: ${offers.map((o) => o.title).join(', ')}.` : ''}`)
    } catch (e) {
      setHere(e instanceof Error ? e.message : String(e))
    }
    setBusy(false)
  }

  if (online === null) return <section className="card empty"><p className="muted">Checking…</p></section>
  if (!online) return <section className="card empty"><h2>Game day</h2><p className="muted">Backend offline. It will reconnect on its own.</p></section>
  if (!fanId) return <section className="card empty"><h2>Game day</h2><p className="muted">No team profile is linked to this member yet.</p></section>

  // A partner matched only through the fan's home venue is in another city: not "nearby".
  const partner = plan?.lava.dining_partner && (plan.lava.dining_partner as { matched_by?: string }).matched_by === 'checkin_venue'
    ? plan.lava.dining_partner : null
  const game = plan?.game ?? null
  const ticketInCart = game ? cart.some((c) => c.id === `ticket-${game.id}`) : false

  function addTicket() {
    if (!game?.ticketPrice) return
    addItem({ id: `ticket-${game.id}`, name: `${game.away} @ ${game.home} ticket`, partner: 'LAVA', priceCents: game.ticketPrice.price_cents })
  }
  const option: EarnOption | undefined = plan?.lava.earn_options?.find((o) => o.program === program)
  const inCart = partner ? cart.some((c) => c.id === `dining-${partner.partner_id}`) : false

  function addDinner() {
    if (!partner || !option) return
    addItem({
      id: `dining-${partner.partner_id}`,
      name: `Dinner at ${partner.name}`,
      partner: option.program,
      priceCents: Math.round(spend * 100),
      earn: option.earn,
    })
  }

  return (
    <div className="stack">
      <section className="card">
        <h2>Plan my game day</h2>
        <p className="muted small">Perks and dining earn from your team profile<span className="sim-label"> (simulated)</span>, plus real restaurants and open tables from Bilt. Nothing is booked.</p>
        <form className="row" onSubmit={(e) => { e.preventDefault(); void run() }}>
          <label className="field grow"><span className="label">Venue</span>
            <input value={venue} list="venues" onChange={(e) => setVenue(e.target.value)} placeholder="Madison Square Garden" maxLength={200} />
            <datalist id="venues">{[...new Set(games.map((g) => g.venue))].map((v) => <option key={v} value={v} />)}</datalist>
          </label>
          <label className="field"><span className="label">Party</span>
            <input type="number" min={1} max={20} value={party} onChange={(e) => setParty(Math.min(20, Math.max(1, Number(e.target.value) || 1)))} />
          </label>
          <button type="submit" disabled={busy || !venue.trim()}>{busy ? 'Planning…' : plan ? 'Refresh plan' : 'Plan it'}</button>
          <button type="button" className="ghost" onClick={checkIn} disabled={busy || !venue.trim()} title="Records a check-in on your team profile (demo data)">I'm here</button>
        </form>
        <p className="muted small">“Plan it” builds the night. “I'm here” checks you in at the venue, which can unlock team perks.</p>
        {here && <p className="small" role="status">{here}</p>}
        {error && <p className="error small">{error}</p>}

        {venues.length > 0 && (
          <div className="venue-pick">
            {venues.filter((v) => v.home).map((v) => {
              const colors = teamColors(fan.team)
              const style = seasonTickets && colors ? {
                background: `linear-gradient(135deg, ${colors.primary} 0%, ${colors.primary} 62%, ${colors.secondary} 62%, ${colors.secondary} 100%)`,
                color: colors.text, borderColor: colors.primary,
              } : undefined
              return (
                <button key={v.name} type="button" style={style}
                  className={`venue-card home ${seasonTickets ? 'season' : ''} ${venue.toLowerCase() === v.name.toLowerCase() ? 'on' : ''}`}
                  onClick={() => pick(v.name)} disabled={busy} aria-pressed={venue.toLowerCase() === v.name.toLowerCase()}>
                  <span className="badge">{seasonTickets ? 'Season pass' : `Your team · ${fan.tier ?? 'fan'}`}</span>
                  <strong className="pass-team">{fan.team}</strong>
                  <span>{v.name} · {v.city}, {v.state}</span>
                  {seasonTickets && <span className="pass-seat">{fan.seat ?? 'Season ticket'}{fan.pass ? ` · Pass ${fan.pass}` : ''}</span>}
                  {v.next && <span className="small">Next: {v.next.away} @ {v.next.home}, {when(v.next.startUtc ?? v.next.date)}</span>}
                  {seasonTickets && <span className="pass-note small sim-label">Simulated pass for the demo</span>}
                </button>
              )
            })}
            <p className="label">All venues <span className="tag sim-label">simulated demo games</span></p>
            <div className="chips">
              {venues.filter((v) => !v.home).map((v) => (
                <button key={v.name} type="button" className={`chip team-chip ${venue.toLowerCase() === v.name.toLowerCase() ? 'on' : ''}`}
                  style={{ ['--team' as string]: teamColors(v.next?.home)?.primary ?? 'var(--line)' }}
                  onClick={() => pick(v.name)} disabled={busy} aria-pressed={venue.toLowerCase() === v.name.toLowerCase()}
                  title={`${v.leagues.join(', ')} · next ${v.next ? `${v.next.away} @ ${v.next.home}` : ''}`}>
                  {v.name} · {v.state}
                </button>
              ))}
            </div>
          </div>
        )}
      </section>

      {plan && (
        <div className="two">
          <section className="card">
            <h2>{plan.lava.team} <small className="tag">{plan.lava.tier}</small></h2>
            {plan.lava.next_home_game
              ? <p><strong>vs {plan.lava.next_home_game.opponent}</strong><br /><span className="muted">{when(plan.lava.next_home_game.date)} · {plan.lava.next_home_game.venue}</span></p>
              : game ? null : <p className="muted">No upcoming game at this venue.</p>}
            {game && (
              <div className="game-here">
                <p><strong>{game.away} @ {game.home}</strong> <small className="tag">{game.league}</small>{game.simulated && <small className="tag sim-label">simulated</small>}<br />
                  <span className="muted">{when(game.startUtc ?? game.date)} · {game.venueName}{game.venueAddress ? `, ${game.venueAddress}` : ''}</span></p>
                {game.ticketPrice && (
                  <div className="row">
                    <span className="price">{dollars(game.ticketPrice.price_cents)} <span className="muted small sim-label">Simulated price</span></span>
                    <div className="grow" />
                    {ticketInCart ? <Link className="button" to="/cart">In cart: view</Link>
                      : <button type="button" onClick={addTicket}>Add ticket</button>}
                  </div>
                )}
                {game.teamTicketUrl && <p className="small"><a href={game.teamTicketUrl} target="_blank" rel="noreferrer">View team tickets</a></p>}
              </div>
            )}
            <p className="muted small">Dinner window: {when(plan.dinner_window.start, plan.dinner_window.zone)} to {when(plan.dinner_window.end, plan.dinner_window.zone)}</p>
            <h3>Your perks</h3>
            {plan.lava.qualifying_offers.length === 0 ? <p className="muted small">None at this tier.</p> : (
              <ul className="list compact">
                {plan.lava.qualifying_offers.map((o) => <li key={o.offer_id}><span>{o.title}</span></li>)}
              </ul>
            )}
            {plan.lava.data_notice && <p className="muted small sim-label">{plan.lava.data_notice}</p>}
          </section>

          <section className="card">
            <h2>Dinner nearby</h2>
            {partner ? (
              <>
                <p><strong>{partner.name}</strong><br />
                  <span className="muted">{partner.cuisine}{partner.walk_minutes_from_venue != null ? ` · ${partner.walk_minutes_from_venue} min walk` : ''}{partner.points_multiplier ? ` · ${partner.points_multiplier}× points` : ''}</span></p>
                {plan.lava.earn_options?.length ? (
                  <div className="field">
                    <span className="label">Earn in</span>
                    <div className="chips">
                      {plan.lava.earn_options.map((o) => (
                        <button key={o.program} type="button" className={`chip ${program === o.program ? 'on' : ''}`} aria-pressed={program === o.program} onClick={() => setProgram(o.program)}>
                          {o.currency} · {o.points_per_dollar}/$
                        </button>
                      ))}
                    </div>
                    <p className="muted small">One program per purchase, never both, nothing is converted.</p>
                  </div>
                ) : <p className="muted small">{plan.lava.bilt_rewards?.reason ?? 'No earn option for this partner.'}</p>}
                <div className="row">
                  <label className="field"><span className="label">Dinner budget ($)</span>
                    <input type="number" min={1} value={spend} onChange={(e) => setSpend(Math.max(1, Number(e.target.value) || 1))} />
                  </label>
                  <div className="grow" />
                  {inCart ? <Link className="button" to="/cart">In cart: view</Link>
                    : <button onClick={addDinner} disabled={!option}>Add dinner {dollars(Math.round(spend * 100))}</button>}
                </div>
                {option && <p className="muted small">Earns about {Math.floor(spend * option.points_per_dollar * (partner.points_multiplier ?? 1)).toLocaleString()} {option.currency} once paid.</p>}
              </>
            ) : <p className="muted">No LAVA dining partner at this venue.</p>}
            {game?.nearbyDining?.length ? (
              <>
                <h3>Steps from the stadium <small className="tag sim-label">simulated</small></h3>
                <ul className="list compact">
                  {game.nearbyDining.map((r) => <NearbyRow key={r.id} spot={r} spendCents={Math.round(spend * 100)} venue={game.venueName ?? venue} />)}
                </ul>
                <p className="muted small">Priced at your planned spend.<span className="sim-label"> Fictional spots for the demo; real restaurants and tables come from Bilt below when signed in.</span></p>
                {!partner && (
                  <label className="field"><span className="label">Planned spend per meal ($)</span>
                    <input type="number" min={1} value={spend} onChange={(e) => setSpend(Math.max(1, Number(e.target.value) || 1))} />
                  </label>
                )}
              </>
            ) : null}
          </section>

          <section className="card two-span">
            <h2>Open tables <small className="tag live-label">Live · Bilt</small></h2>
            <Restaurants data={plan.restaurants} />
            <p className="muted small">{plan.booking.note}</p>
          </section>
        </div>
      )}
    </div>
  )
}

type Restaurant = { merchant_catalog_id?: string; name?: string; ok?: boolean; error?: string; availability?: unknown }

function Restaurants({ data }: { data: GameDayPlan['restaurants'] }) {
  switch (data.status) {
    case 'signed_out': return <p className="muted">Sign in with Bilt (Account) to see real restaurants and open tables.</p>
    case 'no_partner': return <p className="muted">No dining partner here, so there's no cuisine to search for.</p>
    case 'unavailable':
    case 'tools_missing': return <p className="muted">Bilt's restaurant tools aren't available right now.</p>
    case 'error': return <p className="muted">Bilt couldn't search right now. Try again in a moment.</p>
    case 'no_matches': return <p className="muted">Bilt found no matching restaurants nearby.</p>
  }
  const list = (data.restaurants as Restaurant[] | undefined) ?? []
  if (list.length === 0) return <p className="muted">Nothing to show.</p>
  return (
    <ul className="list">
      {list.map((r, i) => {
        const slots = slotTimes(r.availability)
        return (
          <li key={r.merchant_catalog_id ?? i}>
            <div className="grow">
              <strong>{r.name ?? 'Restaurant'}</strong>
              <span className="muted">{!r.ok ? 'Tables unavailable right now' : slots.length ? slots.join(' · ') : 'Availability returned, open Bilt to see times'}</span>
            </div>
          </li>
        )
      })}
    </ul>
  )
}

/** Bilt does not publish the availability shape, so find time-like strings anywhere in it (max 5). */
function slotTimes(value: unknown, out: string[] = [], depth = 0): string[] {
  if (out.length >= 5 || depth > 6 || value == null) return out
  if (typeof value === 'string') {
    if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(value)) out.push(new Date(value).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' }))
  } else if (Array.isArray(value)) value.forEach((v) => slotTimes(v, out, depth + 1))
  else if (typeof value === 'object') Object.values(value as object).forEach((v) => slotTimes(v, out, depth + 1))
  return out
}

/** One SIMULATED nearby restaurant with an Add button (priced at the member's planned spend). */
function NearbyRow({ spot, spendCents, venue }: { spot: NearbySpot; spendCents: number; venue: string }) {
  const { addItem, cart } = useStore()
  const id = `dining-${spot.id}`
  const inCart = cart.some((c) => c.id === id)
  return (
    <li>
      <span className="grow"><strong>{spot.name}</strong> <span className="muted small">{spot.cuisine} · {spot.walk_minutes} min walk · {spot.best_for}</span></span>
      {inCart ? <Link className="button small-btn" to="/cart">In cart</Link>
        : <button type="button" className="small-btn" onClick={() => addItem({ id, name: `${spot.name} near ${venue}`, partner: 'LAVA', priceCents: spendCents })}>Add {dollars(spendCents)}</button>}
    </li>
  )
}

type VenueOption = { name: string; city: string; state: string; leagues: string[]; next: CatalogGame | null; home: boolean }

/** One entry per catalog venue (soonest game first); the fan's home venues first, then by state and name. */
function venueList(games: CatalogGame[], homeVenues: Set<string>): VenueOption[] {
  const byName = new Map<string, VenueOption>()
  for (const g of games) {
    if (!g.venueName || g.status !== 'scheduled') continue
    const v = byName.get(g.venueName) ?? { name: g.venueName, city: g.city ?? '', state: g.state ?? '', leagues: [], next: null, home: homeVenues.has(g.venueName.toLowerCase()) }
    if (!v.leagues.includes(g.league)) v.leagues.push(g.league)
    if (!v.next || (g.startUtc ?? g.date) < (v.next.startUtc ?? v.next.date)) v.next = g
    byName.set(g.venueName, v)
  }
  return [...byName.values()].sort((a, b) => Number(b.home) - Number(a.home) || a.state.localeCompare(b.state) || a.name.localeCompare(b.name))
}

import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link, navigate } from '../router'
import { useStore } from '../store'
import type { LavaEvent, Suggestion } from '../types'
import { EventCard, PickRow, SampleTag } from './shared'

const PROMPTS = ['Plan a Knicks night with dinner', 'Weekend in Miami for the Heat game', 'Cheapest way to get to the arena']

export default function Home() {
  const { send, signedIn, online } = useStore()
  const [events, setEvents] = useState<api.Result<LavaEvent[]> | null>(null)
  const [picks, setPicks] = useState<api.Result<Suggestion[]> | null>(null)

  useEffect(() => {
    api.events().then(setEvents)
    api.suggestions({ preferences: ['basketball', 'dining'], bought: [] }).then(setPicks)
  }, [])

  const ask = (text: string) => {
    send(text)
    navigate('/concierge')
  }

  return (
    <div className="stack">
      <section className="hero">
        <div>
          <h1>Game night, planned end to end.</h1>
          <p>Tickets, dinner and the ride, picked around your Bilt and LAVA perks, paid in one Bilt checkout.</p>
          <form className="row" onSubmit={(e) => { e.preventDefault(); const t = new FormData(e.currentTarget).get('q'); if (t) ask(String(t)) }}>
            <input name="q" placeholder="What are you planning?" aria-label="Ask the concierge" />
            <button>Ask</button>
          </form>
          <div className="chips">
            {PROMPTS.map((p) => <button key={p} className="chip" onClick={() => ask(p)}>{p}</button>)}
          </div>
        </div>
        {online && !signedIn && (
          <aside className="card soft">
            <strong>Connect your Bilt account</strong>
            <p className="muted">So the concierge can use your real points and perks.</p>
            <a className="button" href={api.loginUrl}>Sign in with Bilt</a>
          </aside>
        )}
      </section>

      <div className="two">
        <section className="card">
          <div className="head"><h2>Coming up <SampleTag show={!!events && !events.live} /></h2><Link to="/events">All events →</Link></div>
          {!events ? <p className="muted">Loading…</p> : events.data.slice(0, 3).map((e) => <EventCard key={e.id} e={e} />)}
        </section>
        <section className="card">
          <div className="head"><h2>Picked for you <SampleTag show={!!picks && !picks.live} /></h2><Link to="/for-you">More →</Link></div>
          {!picks ? <p className="muted">Loading…</p> : <ul className="list">{picks.data.map((s) => <PickRow key={s.id} s={s} />)}</ul>}
        </section>
      </div>
    </div>
  )
}
